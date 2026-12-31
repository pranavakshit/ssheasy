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
               echo \"ACTIVE=$(systemctl is-active xrdp 2>/dev/null || service xrdp status >/dev/null 2>&1 && echo active || echo inactive)\"; \
               echo \"DESKTOP=$(ls /usr/share/xsessions 2>/dev/null | head -n 5 | tr '\\n' ' ')\"; \
               echo \"OS=$(uname -s 2>/dev/null || echo unknown)\"; \
               echo \"PORT3389=$( (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ':3389 ' && echo yes || echo no)\"; \
               echo \"PORT5900=$( (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ':5900 ' && echo yes || echo no)\"";
    sessions.exec_command(session_id, cmd, 10).await
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDesktopProbe {
    pub os_family: String, // "linux" | "freebsd" | "windows" | "macos" | "android"
    pub distro: String,
    pub protocol: String,  // "rdp" | "vnc" | "unsupported"
    pub remote_port: u16,
    pub ready: bool,
    pub needs_sudo_password: bool,
    pub message: String,
}

/// Inspects any target SSH VM OS (Linux/BSD distros, Windows, macOS, Android/Termux).
pub async fn probe_remote_desktop(
    sessions: Arc<SessionManager>,
    session_id: &str,
) -> Result<RemoteDesktopProbe, String> {
    let probe = r#"
if [ -n "$TERMUX_VERSION" ] || [ -d /data/data/com.termux ]; then
  echo "FAMILY=android"
  (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ':5900 ' && echo "READY=yes" || echo "READY=no"
  echo "DISTRO=Android (Termux)"
  exit 0
fi
UNAME="$(uname -s 2>/dev/null || echo unknown)"
case "$UNAME" in
  Darwin*)
    echo "FAMILY=macos"
    echo "DISTRO=$(sw_vers -productName 2>/dev/null || echo macOS) $(sw_vers -productVersion 2>/dev/null || true)"
    (netstat -an 2>/dev/null | grep -q '\.5900 .*LISTEN' || lsof -iTCP:5900 -sTCP:LISTEN >/dev/null 2>&1) && echo "READY=yes" || echo "READY=no"
    ;;
  MINGW*|MSYS*|CYGWIN*)
    echo "FAMILY=windows"
    echo "DISTRO=Windows"
    echo "READY=check"
    ;;
  FreeBSD*)
    echo "FAMILY=freebsd"
    echo "DISTRO=FreeBSD"
    (command -v xrdp >/dev/null 2>&1 && sockstat -4l 2>/dev/null | grep -q ':3389 ') && echo "READY=yes" || echo "READY=no"
    ;;
  Linux*)
    echo "FAMILY=linux"
    echo "DISTRO=$(grep PRETTY_NAME /etc/os-release 2>/dev/null | head -n1 | cut -d= -f2- | tr -d '"')"
    (command -v xrdp >/dev/null 2>&1 && (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ':3389 ') && echo "READY=yes" || echo "READY=no"
    (id -nG xrdp 2>/dev/null | grep -qw ssl-cert) && echo "SSLCERT=yes" || echo "SSLCERT=no"
    (grep -qs 'dbus-run-session' "$HOME/.xsession" /etc/xrdp/startwm.sh 2>/dev/null) && echo "DBUS_FIX=yes" || echo "DBUS_FIX=no"
    ;;
  *)
    echo "FAMILY=windows"
    echo "DISTRO=Windows"
    echo "READY=check"
    ;;
esac
( [ "$(id -u 2>/dev/null || echo 1)" = "0" ] || sudo -n true >/dev/null 2>&1 ) && echo "SUDO_OK=yes" || echo "SUDO_OK=no"
"#;
    let raw = sessions.exec_command(session_id, probe, 12).await.unwrap_or_default();
    let mut kv: HashMap<String, String> = HashMap::new();
    for line in raw.lines() {
        if let Some((k, v)) = line.split_once('=') {
            kv.insert(k.trim().to_string(), v.trim().to_string());
        }
    }
    let family = kv.get("FAMILY").map(String::as_str).unwrap_or("linux");
    let distro = kv.get("DISTRO").cloned().unwrap_or_else(|| family.to_string());
    let sudo_ok = kv.get("SUDO_OK").map(String::as_str) == Some("yes");
    let ready_flag = kv.get("READY").map(String::as_str) == Some("yes");
    let ssl_ok = kv.get("SSLCERT").map(String::as_str) == Some("yes");
    let dbus_ok = kv.get("DBUS_FIX").map(String::as_str) == Some("yes");

    match family {
        "macos" => Ok(RemoteDesktopProbe {
            os_family: "macos".into(),
            distro,
            protocol: "vnc".into(),
            remote_port: 5900,
            ready: ready_flag,
            needs_sudo_password: !ready_flag && !sudo_ok,
            message: if ready_flag {
                "Apple Screen Sharing (VNC :5900) is active.".into()
            } else {
                "macOS uses Screen Sharing (VNC :5900) instead of XRDP. Enable Screen Sharing in System Settings or grant sudo to start it.".into()
            },
        }),
        "android" => Ok(RemoteDesktopProbe {
            os_family: "android".into(),
            distro,
            protocol: if ready_flag { "vnc".into() } else { "unsupported".into() },
            remote_port: 5900,
            ready: ready_flag,
            needs_sudo_password: false,
            message: if ready_flag {
                "Termux VNC server detected on :5900.".into()
            } else {
                "Android has no XRDP/Xorg. For full-device control use ADB + scrcpy, or start a VNC server inside Termux on :5900.".into()
            },
        }),
        "windows" => {
            let ps = r#"powershell.exe -NoProfile -Command "$ed=(Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion').EditionID; $d=(Get-ItemProperty 'HKLM:\System\CurrentControlSet\Control\Terminal Server').fDenyTSConnections; $s=(Get-Service TermService).Status; Write-Output ('ED='+$ed); Write-Output ('DENY='+$d); Write-Output ('SVC='+$s)""#;
            let win_raw = sessions.exec_command(session_id, ps, 12).await.unwrap_or_default();
            let is_home = win_raw.to_ascii_lowercase().contains("core");
            let svc_run = win_raw.contains("SVC=Running") && win_raw.contains("DENY=0");
            Ok(RemoteDesktopProbe {
                os_family: "windows".into(),
                distro: if is_home { "Windows Home".into() } else { "Windows".into() },
                protocol: if is_home { "unsupported".into() } else { "rdp".into() },
                remote_port: 3389,
                ready: svc_run && !is_home,
                needs_sudo_password: !svc_run && !is_home,
                message: if is_home {
                    "Windows Home does not include the native RDP host (TermService). Upgrade to Pro/Enterprise/Server or use a VNC server on :5900.".into()
                } else if svc_run {
                    "Native Windows RDP (TermService :3389) is active.".into()
                } else {
                    "Windows RDP service can be enabled with administrator privileges.".into()
                },
            })
        }
        "freebsd" => Ok(RemoteDesktopProbe {
            os_family: "freebsd".into(),
            distro,
            protocol: "rdp".into(),
            remote_port: 3389,
            ready: ready_flag,
            needs_sudo_password: !ready_flag && !sudo_ok,
            message: if ready_flag {
                "FreeBSD XRDP is active on :3389.".into()
            } else {
                "Will install missing xrdp/xorgxrdp/xfce packages and start XRDP.".into()
            },
        }),
        _ => {
            let fully_ready = ready_flag && ssl_ok && dbus_ok;
            Ok(RemoteDesktopProbe {
                os_family: "linux".into(),
                distro,
                protocol: "rdp".into(),
                remote_port: 3389,
                ready: fully_ready,
                needs_sudo_password: !fully_ready && !sudo_ok,
                message: if fully_ready {
                    "XRDP is installed, TLS-ready (ssl-cert), and D-Bus isolated.".into()
                } else if ready_flag {
                    "XRDP detected — applying D-Bus isolation & ssl-cert TLS anti-crash repair before launch.".into()
                } else {
                    "Will detect distro, install only missing XRDP/desktop packages, apply D-Bus/TLS fix, and wait for :3389.".into()
                },
            })
        }
    }
}

/// Idempotent cross-OS setup & anti-crash repair script (skips install if already present).
pub fn build_remote_desktop_setup_script(os_family: &str) -> &'static str {
    match os_family {
        "windows" => {
            r#"powershell.exe -NoProfile -Command "Set-ItemProperty -Path 'HKLM:\System\CurrentControlSet\Control\Terminal Server' -Name 'fDenyTSConnections' -Value 0; Set-Service TermService -StartupType Automatic; Start-Service TermService; Enable-NetFirewallRule -DisplayGroup 'Remote Desktop' -ErrorAction SilentlyContinue""#
        }
        "macos" => {
            r#"sudo -n launchctl load -w /System/Library/LaunchDaemons/com.apple.screensharing.plist 2>/dev/null || echo 'ENABLE_SHARING_MANUALLY'"#
        }
        "freebsd" => {
            r#"set -e
SUDO=""
[ "$(id -u)" != "0" ] && SUDO="sudo -n"
command -v xrdp >/dev/null 2>&1 || $SUDO pkg install -y xrdp xorgxrdp xfce
$SUDO sysrc xrdp_enable=YES xrdp_sesman_enable=YES
cat > "$HOME/.xsession" << 'EOF'
#!/bin/sh
unset DBUS_SESSION_BUS_ADDRESS SESSION_MANAGER XDG_SESSION_ID
exec dbus-run-session -- startxfce4
EOF
chmod +x "$HOME/.xsession"
$SUDO service xrdp restart && $SUDO service xrdp-sesman restart
echo "SETUP_OK=yes""#
        }
        _ => {
            // Linux universal: Debian/Ubuntu/Mint/Kali/Pop!_OS, Fedora, RHEL/Rocky/Alma/CentOS/Oracle,
            // Arch/Manjaro, openSUSE, Alpine (OpenRC) + D-Bus isolation + ssl-cert + Polkit colord fix!
            r#"set -e
SUDO=""
[ "$(id -u)" != "0" ] && SUDO="sudo -n"

NEED_INSTALL=0
command -v xrdp >/dev/null 2>&1 || NEED_INSTALL=1
(command -v startxfce4 >/dev/null 2>&1 || command -v gnome-session >/dev/null 2>&1 || command -v mate-session >/dev/null 2>&1 || command -v startplasma-x11 >/dev/null 2>&1 || command -v startlxqt >/dev/null 2>&1 || command -v openbox-session >/dev/null 2>&1 || command -v icewm-session >/dev/null 2>&1) || NEED_INSTALL=1
(command -v dbus-run-session >/dev/null 2>&1 || command -v dbus-launch >/dev/null 2>&1) || NEED_INSTALL=1

if [ "$NEED_INSTALL" = "1" ]; then
  if command -v apt-get >/dev/null 2>&1; then
    $SUDO env DEBIAN_FRONTEND=noninteractive apt-get update -y
    $SUDO env DEBIAN_FRONTEND=noninteractive apt-get install -y xrdp xorgxrdp xfce4 xfce4-goodies dbus-x11
  elif command -v dnf >/dev/null 2>&1; then
    $SUDO dnf install -y oracle-epel-release-el* 2>/dev/null || $SUDO dnf install -y epel-release 2>/dev/null || true
    $SUDO dnf config-manager --set-enabled crb 2>/dev/null || $SUDO dnf config-manager --set-enabled powertools 2>/dev/null || true
    $SUDO dnf install -y xrdp xorgxrdp xfce4-session xfwm4 xfce4-panel xfdesktop xfce4-terminal dbus-x11 || $SUDO dnf install -y xrdp tigervnc-server xfce4-session xfwm4 xfce4-panel dbus-x11
  elif command -v yum >/dev/null 2>&1; then
    $SUDO yum install -y epel-release 2>/dev/null || true
    $SUDO yum install -y xrdp xorgxrdp xfce4-session xfwm4 xfce4-panel dbus-x11 || $SUDO yum install -y xrdp tigervnc-server xfce4-session xfwm4 xfce4-panel dbus-x11
  elif command -v pacman >/dev/null 2>&1; then
    $SUDO pacman -Sy --noconfirm xrdp xorg-server xfce4 xfce4-goodies dbus || true
    $SUDO pacman -S --noconfirm xorgxrdp 2>/dev/null || true
  elif command -v zypper >/dev/null 2>&1; then
    $SUDO zypper --non-interactive install xrdp xorgxrdp xfce4-session xfwm4 xfce4-panel dbus-1-x11
  elif command -v apk >/dev/null 2>&1; then
    $SUDO apk add xrdp xorgxrdp xfce4 dbus-x11 xorg-server font-noto
  else
    echo "UNSUPPORTED_PM=yes"
    exit 2
  fi
fi

# Detect available desktop session
DE_CMD="startxfce4"
for c in startxfce4 mate-session startlxqt startplasma-x11 gnome-session openbox-session icewm-session; do
  if command -v "$c" >/dev/null 2>&1; then DE_CMD="$c"; break; fi
done

# Fix XRDP TLS private key read permission (ssl-cert group)
if getent group ssl-cert >/dev/null 2>&1 && id xrdp >/dev/null 2>&1; then
  $SUDO usermod -aG ssl-cert xrdp 2>/dev/null || true
fi

# Isolate D-Bus per session so concurrent/stale sessions (:10 vs :11) never collide & close immediately!
DBUS_WRAP="dbus-run-session --"
command -v dbus-run-session >/dev/null 2>&1 || DBUS_WRAP="dbus-launch --exit-with-session"
cat > "$HOME/.xsession" << EOF
#!/bin/sh
unset DBUS_SESSION_BUS_ADDRESS SESSION_MANAGER XDG_SESSION_ID
exec $DBUS_WRAP $DE_CMD
EOF
chmod +x "$HOME/.xsession"

if [ -f /etc/xrdp/startwm.sh ] && ! grep -q "EASYSSH-DBUS-FIX" /etc/xrdp/startwm.sh 2>/dev/null; then
  $SUDO cp /etc/xrdp/startwm.sh /etc/xrdp/startwm.sh.easyssh.bak 2>/dev/null || true
  $SUDO sh -c "cat > /etc/xrdp/startwm.sh << 'WM_EOF'
#!/bin/sh
# EASYSSH-DBUS-FIX: isolate D-Bus session bus per XRDP display
if [ -r /etc/default/locale ]; then . /etc/default/locale; export LANG LANGUAGE; fi
unset DBUS_SESSION_BUS_ADDRESS SESSION_MANAGER XDG_SESSION_ID
if [ -x \"\$HOME/.xsession\" ]; then exec \"\$HOME/.xsession\"; fi
exec $DBUS_WRAP $DE_CMD
WM_EOF
chmod +x /etc/xrdp/startwm.sh"
fi

# Suppress headless Polkit colord auth popup
if [ -d /etc/polkit-1/rules.d ]; then
  $SUDO sh -c 'cat > /etc/polkit-1/rules.d/02-easyssh-colord.rules << "PK_EOF"
polkit.addRule(function(action, subject) {
  if ((action.id == "org.freedesktop.color-manager.create-device" ||
       action.id == "org.freedesktop.color-manager.create-profile" ||
       action.id == "org.freedesktop.color-manager.delete-device" ||
       action.id == "org.freedesktop.color-manager.delete-profile" ||
       action.id == "org.freedesktop.color-manager.modify-device" ||
       action.id == "org.freedesktop.color-manager.modify-profile") &&
      subject.isInGroup("users")) {
    return polkit.Result.YES;
  }
});
PK_EOF'
fi

# Enable & restart XRDP service
if command -v systemctl >/dev/null 2>&1; then
  $SUDO systemctl enable xrdp xrdp-sesman 2>/dev/null || $SUDO systemctl enable xrdp 2>/dev/null || true
  $SUDO systemctl restart xrdp-sesman xrdp 2>/dev/null || $SUDO systemctl restart xrdp
elif command -v rc-service >/dev/null 2>&1; then
  $SUDO rc-update add xrdp default 2>/dev/null || true
  $SUDO rc-service xrdp restart
else
  $SUDO service xrdp restart
fi

# Wait up to 15s for :3389 listener
for i in $(seq 1 15); do
  if (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ':3389 '; then
    echo "SETUP_OK=yes"
    exit 0
  fi
  sleep 1
done
echo "SETUP_TIMEOUT=yes"
exit 1"#
        }
    }
}

pub async fn run_remote_desktop_setup(
    sessions: Arc<SessionManager>,
    session_id: &str,
    os_family: &str,
) -> Result<String, String> {
    let script = build_remote_desktop_setup_script(os_family);
    sessions.exec_command(session_id, script, 240).await
}
