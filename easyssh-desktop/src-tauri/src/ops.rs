use crate::session::SessionManager;
use easyssh_core::models::{
    ContainerInfo, CpuSnapshot, DiskMount, GpuStat, ListeningPort, MemorySnapshot,
    NetInterfaceStat, ProcessInfo, SecurityPosture, SystemdUnit,
};
use easyssh_core::parsers::{
    compute_cpu_snapshot, merge_docker_stats, parse_df_posix, parse_docker_ps_json,
    parse_nvidia_smi, parse_proc_meminfo, parse_proc_net_dev, parse_proc_stat_counters,
    parse_ps_aux, parse_security_posture, parse_ss_tulpn, parse_systemctl_units,
};
use easyssh_core::shell::{
    ops_cmd, shell_quote, validate_container_id, validate_pid, validate_systemd_unit,
};
use serde::Serialize;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Instant;

#[derive(Default)]
pub struct MonitorState {
    prev_cpu: Mutex<HashMap<String, HashMap<String, (u64, u64)>>>,
    prev_net: Mutex<HashMap<String, (HashMap<String, (u64, u64)>, Instant)>>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct MonitorSnapshot {
    pub os_name: String,
    pub kernel: String,
    pub uptime: String,
    pub users: u32,
    pub cpu: CpuSnapshot,
    pub memory: MemorySnapshot,
    pub disks: Vec<DiskMount>,
    pub net: Vec<NetInterfaceStat>,
    pub listening_ports: Vec<ListeningPort>,
    pub gpus: Vec<GpuStat>,
    #[serde(default)]
    pub arch: String,
    #[serde(default)]
    pub logged_users_detail: String,
}

const SEC_MARK: &str = "===EASYSSH_SEP===";

pub async fn fetch_monitor_snapshot(
    sessions: Arc<SessionManager>,
    mon: Arc<MonitorState>,
    session_id: &str,
) -> Result<MonitorSnapshot, String> {
    let script = format!(
        "grep PRETTY_NAME /etc/os-release 2>/dev/null | head -n1 | cut -d= -f2- | tr -d '\"'; \
        echo '{SEC_MARK}'; uname -r; \
        echo '{SEC_MARK}'; uptime -p 2>/dev/null || uptime; \
        echo '{SEC_MARK}'; who 2>/dev/null | wc -l; \
        echo '{SEC_MARK}'; cat /proc/stat; \
        echo '{SEC_MARK}'; cat /proc/loadavg; \
        echo '{SEC_MARK}'; cat /proc/meminfo; \
        echo '{SEC_MARK}'; df -B1 -P 2>/dev/null; \
        echo '{SEC_MARK}'; cat /proc/net/dev; \
        echo '{SEC_MARK}'; (ss -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null); \
        echo '{SEC_MARK}'; (command -v nvidia-smi >/dev/null 2>&1 && nvidia-smi --query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw --format=csv,noheader,nounits 2>/dev/null || true); \
        echo '{SEC_MARK}'; uname -m 2>/dev/null || true; \
        echo '{SEC_MARK}'; who 2>/dev/null | awk '{{print $1 \" (\" $2 \")\"}}' | paste -sd ', ' - || true"
    );
    let raw = sessions.exec_command(session_id, &script, 12).await?;
    let parts: Vec<&str> = raw.split(SEC_MARK).map(|s| s.trim()).collect();
    let get = |i: usize| parts.get(i).copied().unwrap_or("");

    let curr_cpu = parse_proc_stat_counters(get(4));
    let prev_cpu = mon
        .prev_cpu
        .lock()
        .unwrap()
        .insert(session_id.to_string(), curr_cpu.clone())
        .unwrap_or_default();
    let cpu = compute_cpu_snapshot(&prev_cpu, &curr_cpu, get(5));
    let memory = parse_proc_meminfo(get(6));
    let disks = parse_df_posix(get(7));

    let (prev_net, elapsed) = {
        let map = mon.prev_net.lock().unwrap();
        match map.get(session_id) {
            Some((m, t)) => (m.clone(), t.elapsed().as_secs_f64()),
            None => (HashMap::new(), 1.0),
        }
    };
    let (net, curr_net) = parse_proc_net_dev(get(8), &prev_net, elapsed);
    mon.prev_net
        .lock()
        .unwrap()
        .insert(session_id.to_string(), (curr_net, Instant::now()));

    Ok(MonitorSnapshot {
        os_name: get(0).to_string(),
        kernel: get(1).to_string(),
        uptime: get(2).to_string(),
        users: get(3).parse().unwrap_or(0),
        cpu,
        memory,
        disks,
        net,
        listening_ports: parse_ss_tulpn(get(9)),
        gpus: parse_nvidia_smi(get(10)),
        arch: get(11).to_string(),
        logged_users_detail: get(12).to_string(),
    })
}

pub async fn list_processes(sessions: Arc<SessionManager>, session_id: &str) -> Result<Vec<ProcessInfo>, String> {
    let raw = sessions
        .exec_command(session_id, "ps aux --sort=-%cpu | head -n 120", 10)
        .await?;
    Ok(parse_ps_aux(&raw))
}

pub async fn kill_process(
    sessions: Arc<SessionManager>,
    session_id: &str,
    pid: u32,
    signal: &str,
    use_sudo: bool,
) -> Result<(), String> {
    validate_pid(pid).map_err(|e| e.to_string())?;
    let sig = match signal {
        "SIGTERM" | "TERM" => "-TERM",
        "SIGKILL" | "KILL" => "-KILL",
        _ => return Err("Only SIGTERM or SIGKILL is permitted.".to_string()),
    };
    let pid_s = pid.to_string();
    let cmd = ops_cmd(use_sudo, &["kill", sig, &pid_s]).map_err(|e| e.to_string())?;
    let _ = sessions.exec_command(session_id, &cmd, 8).await?;
    Ok(())
}

pub async fn list_systemd_units(
    sessions: Arc<SessionManager>,
    session_id: &str,
) -> Result<Vec<SystemdUnit>, String> {
    let raw = sessions
        .exec_command(
            session_id,
            "systemctl list-units --type=service --all --no-pager --no-legend 2>/dev/null",
            12,
        )
        .await?;
    Ok(parse_systemctl_units(&raw))
}

pub async fn systemd_action(
    sessions: Arc<SessionManager>,
    session_id: &str,
    unit: &str,
    action: &str,
    use_sudo: bool,
) -> Result<(), String> {
    validate_systemd_unit(unit).map_err(|e| e.to_string())?;
    if !matches!(action, "start" | "stop" | "restart" | "reload") {
        return Err("Unsupported systemd action.".to_string());
    }
    let cmd = ops_cmd(use_sudo, &["systemctl", action, unit]).map_err(|e| e.to_string())?;
    let _ = sessions.exec_command(session_id, &cmd, 20).await?;
    Ok(())
}

pub async fn fetch_journal(
    sessions: Arc<SessionManager>,
    session_id: &str,
    unit: &str,
    lines: u32,
    use_sudo: bool,
) -> Result<String, String> {
    validate_systemd_unit(unit).map_err(|e| e.to_string())?;
    let n = lines.clamp(10, 500).to_string();
    let cmd = ops_cmd(use_sudo, &["journalctl", "-u", unit, "-n", &n, "--no-pager"])
        .map_err(|e| e.to_string())?;
    sessions.exec_command(session_id, &cmd, 12).await
}

pub async fn fetch_security_posture(
    sessions: Arc<SessionManager>,
    session_id: &str,
) -> Result<SecurityPosture, String> {
    let script = "\
        echo \"PERMIT_ROOT=$(grep -iE '^\\s*PermitRootLogin\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print $2}')\"; \
        echo \"PASS_AUTH=$(grep -iE '^\\s*PasswordAuthentication\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print $2}')\"; \
        echo \"UFW=$( (ufw status 2>/dev/null | head -n1) || echo 'unavailable')\"; \
        echo \"FAIL2BAN=$( (systemctl is-active fail2ban 2>/dev/null) || echo 'inactive')\"; \
        echo \"UPDATES=$( (apt list --upgradable 2>/dev/null | tail -n +2 | grep -ci security) || echo 0)\"; \
        echo \"FAILED_LOGINS=$( (grep -c 'Failed password' /var/log/auth.log 2>/dev/null) || echo 0)\"";
    let raw = sessions.exec_command(session_id, script, 12).await?;
    Ok(parse_security_posture(&raw))
}

// ─── Phase 5: Docker / Podman Helpers (ready here cleanly!) ──────────────

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ContainerListResult {
    pub runtime: String, // "docker" | "podman" | "none"
    pub containers: Vec<ContainerInfo>,
    pub error: Option<String>,
}

async fn detect_runtime(sessions: &Arc<SessionManager>, session_id: &str) -> Result<String, String> {
    let out = sessions
        .exec_command(
            session_id,
            "if command -v docker >/dev/null 2>&1; then echo docker; elif command -v podman >/dev/null 2>&1; then echo podman; else echo none; fi",
            6,
        )
        .await?;
    Ok(out.trim().to_string())
}

pub async fn list_containers(
    sessions: Arc<SessionManager>,
    session_id: &str,
    use_sudo: bool,
) -> Result<ContainerListResult, String> {
    let runtime = detect_runtime(&sessions, session_id).await?;
    if runtime == "none" {
        return Ok(ContainerListResult {
            runtime,
            containers: vec![],
            error: Some("Neither docker nor podman is installed on this host.".into()),
        });
    }
    let ps_cmd = ops_cmd(use_sudo, &[&runtime, "ps", "-a", "--format", "{{json .}}"])
        .map_err(|e| e.to_string())?;
    let ps_raw = sessions.exec_command(session_id, &ps_cmd, 15).await?;
    if ps_raw.to_lowercase().contains("permission denied") {
        return Ok(ContainerListResult {
            runtime,
            containers: vec![],
            error: Some("Permission denied. Enable 'Use sudo -n for Docker/Systemd' in this host profile.".into()),
        });
    }
    let mut containers = parse_docker_ps_json(&ps_raw);
    if !containers.is_empty() {
        let stats_cmd = ops_cmd(
            use_sudo,
            &[&runtime, "stats", "--no-stream", "--format", "{{json .}}"],
        )
        .map_err(|e| e.to_string())?;
        if let Ok(stats_raw) = sessions.exec_command(session_id, &stats_cmd, 12).await {
            merge_docker_stats(&mut containers, &stats_raw);
        }
    }
    Ok(ContainerListResult {
        runtime,
        containers,
        error: None,
    })
}

pub async fn container_action(
    sessions: Arc<SessionManager>,
    session_id: &str,
    runtime: &str,
    container_id: &str,
    action: &str,
    use_sudo: bool,
) -> Result<(), String> {
    if !matches!(runtime, "docker" | "podman") {
        return Err("Unsupported container runtime.".to_string());
    }
    validate_container_id(container_id).map_err(|e| e.to_string())?;
    if !matches!(action, "start" | "stop" | "restart" | "pause" | "unpause" | "rm") {
        return Err("Unsupported container action.".to_string());
    }
    let cmd = if action == "rm" {
        ops_cmd(use_sudo, &[runtime, "rm", "-f", container_id])
    } else {
        ops_cmd(use_sudo, &[runtime, action, container_id])
    }
    .map_err(|e| e.to_string())?;
    let _ = sessions.exec_command(session_id, &cmd, 30).await?;
    Ok(())
}

pub async fn container_logs(
    sessions: Arc<SessionManager>,
    session_id: &str,
    runtime: &str,
    container_id: &str,
    tail: u32,
    use_sudo: bool,
) -> Result<String, String> {
    if !matches!(runtime, "docker" | "podman") {
        return Err("Unsupported container runtime.".to_string());
    }
    validate_container_id(container_id).map_err(|e| e.to_string())?;
    let n = tail.clamp(20, 1000).to_string();
    let cmd = ops_cmd(use_sudo, &[runtime, "logs", "--tail", &n, container_id])
        .map_err(|e| e.to_string())?;
    sessions.exec_command(session_id, &cmd, 15).await
}

pub async fn container_inspect(
    sessions: Arc<SessionManager>,
    session_id: &str,
    runtime: &str,
    container_id: &str,
    use_sudo: bool,
) -> Result<String, String> {
    if !matches!(runtime, "docker" | "podman") {
        return Err("Unsupported container runtime.".to_string());
    }
    validate_container_id(container_id).map_err(|e| e.to_string())?;
    let cmd = ops_cmd(use_sudo, &[runtime, "inspect", container_id]).map_err(|e| e.to_string())?;
    sessions.exec_command(session_id, &cmd, 15).await
}

pub async fn list_images_and_volumes(
    sessions: Arc<SessionManager>,
    session_id: &str,
    runtime: &str,
    use_sudo: bool,
) -> Result<(String, String), String> {
    if !matches!(runtime, "docker" | "podman") {
        return Err("Unsupported container runtime.".to_string());
    }
    let img_cmd = ops_cmd(
        use_sudo,
        &[runtime, "images", "--format", "{{.Repository}}:{{.Tag}}\t{{.Size}}\t{{.ID}}"],
    )
    .map_err(|e| e.to_string())?;
    let vol_cmd = ops_cmd(
        use_sudo,
        &[runtime, "volume", "ls", "--format", "{{.Name}}\t{{.Driver}}"],
    )
    .map_err(|e| e.to_string())?;
    let imgs = sessions.exec_command(session_id, &img_cmd, 12).await.unwrap_or_default();
    let vols = sessions.exec_command(session_id, &vol_cmd, 12).await.unwrap_or_default();
    Ok((imgs, vols))
}

pub async fn prune_images(
    sessions: Arc<SessionManager>,
    session_id: &str,
    runtime: &str,
    use_sudo: bool,
) -> Result<String, String> {
    if !matches!(runtime, "docker" | "podman") {
        return Err("Unsupported container runtime.".to_string());
    }
    let cmd = ops_cmd(use_sudo, &[runtime, "image", "prune", "-f"]).map_err(|e| e.to_string())?;
    sessions.exec_command(session_id, &cmd, 30).await
}

pub async fn compose_action(
    sessions: Arc<SessionManager>,
    session_id: &str,
    project: &str,
    action: &str,
    use_sudo: bool,
) -> Result<String, String> {
    validate_container_id(project).map_err(|e| e.to_string())?;
    if !matches!(action, "up" | "restart" | "down") {
        return Err("Unsupported compose action.".to_string());
    }
    let prefix = if use_sudo { "sudo -n " } else { "" };
    let qp = shell_quote(project).map_err(|e| e.to_string())?;
    let sub = match action {
        "up" => "up -d",
        "restart" => "restart",
        _ => "down",
    };
    let cmd = format!("{prefix}docker compose -p {qp} {sub}");
    sessions.exec_command(session_id, &cmd, 60).await
}

// ─── Phase 6: Power & XRDP Helpers ───────────────────────────────────────

pub async fn power_action(
    sessions: Arc<SessionManager>,
    session_id: &str,
    action: &str,
    use_sudo: bool,
) -> Result<String, String> {
    let args: &[&str] = match action {
        "reboot" => &["shutdown", "-r", "now"],
        "shutdown" => &["shutdown", "-h", "now"],
        _ => return Err("Unsupported power action.".to_string()),
    };
    let cmd = ops_cmd(use_sudo, args).map_err(|e| e.to_string())?;
    sessions.exec_command(session_id, &cmd, 10).await
}

pub async fn xrdp_status(sessions: Arc<SessionManager>, session_id: &str) -> Result<String, String> {
    let cmd = "echo \"INSTALLED=$(command -v xrdp >/dev/null 2>&1 && echo yes || echo no)\"; \
               echo \"ACTIVE=$(systemctl is-active xrdp 2>/dev/null || echo inactive)\"; \
               echo \"DESKTOP=$(ls /usr/share/xsessions 2>/dev/null | head -n 5 | tr '\\n' ' ')\"";
    sessions.exec_command(session_id, cmd, 10).await
}
