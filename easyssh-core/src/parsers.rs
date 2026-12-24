use crate::models::{
    AuthMethod, ConnectionProfile, ContainerInfo, CpuSnapshot, DiskMount, GpuStat, ListeningPort,
    MemorySnapshot, NetInterfaceStat, ProcessInfo, SecurityPosture, SystemdUnit,
};
use std::collections::HashMap;

/// Parses `/proc/stat` CPU counters into (label -> (idle, total)).
pub fn parse_proc_stat_counters(raw: &str) -> HashMap<String, (u64, u64)> {
    let mut map = HashMap::new();
    for line in raw.lines() {
        if !line.starts_with("cpu") {
            continue;
        }
        let parts: Vec<&str> = line.split_whitespace().collect();
        if parts.len() < 5 {
            continue;
        }
        let vals: Vec<u64> = parts[1..].iter().filter_map(|v| v.parse().ok()).collect();
        if vals.len() < 4 {
            continue;
        }
        let idle = vals[3] + vals.get(4).copied().unwrap_or(0);
        let total: u64 = vals.iter().sum();
        map.insert(parts[0].to_string(), (idle, total));
    }
    map
}

pub fn compute_cpu_snapshot(
    prev: &HashMap<String, (u64, u64)>,
    curr: &HashMap<String, (u64, u64)>,
    loadavg: &str,
) -> CpuSnapshot {
    let calc = |key: &str| -> f32 {
        match (prev.get(key), curr.get(key)) {
            (Some(&(pi, pt)), Some(&(ci, ct))) if ct > pt => {
                let dt = (ct - pt) as f32;
                let di = ci.saturating_sub(pi) as f32;
                ((dt - di) / dt * 100.0).clamp(0.0, 100.0)
            }
            _ => 0.0,
        }
    };
    let mut core_keys: Vec<&String> = curr
        .keys()
        .filter(|k| k.len() > 3 && k.starts_with("cpu"))
        .collect();
    core_keys.sort_by_key(|k| k[3..].parse::<u32>().unwrap_or(u32::MAX));
    let per_core_percent = core_keys.into_iter().map(|k| calc(k)).collect();
    let loads: Vec<f32> = loadavg
        .split_whitespace()
        .take(3)
        .filter_map(|s| s.parse().ok())
        .collect();
    CpuSnapshot {
        total_percent: calc("cpu"),
        per_core_percent,
        load_1m: loads.first().copied().unwrap_or(0.0),
        load_5m: loads.get(1).copied().unwrap_or(0.0),
        load_15m: loads.get(2).copied().unwrap_or(0.0),
    }
}

pub fn parse_proc_meminfo(raw: &str) -> MemorySnapshot {
    let mut kv: HashMap<&str, u64> = HashMap::new();
    for line in raw.lines() {
        if let Some((k, rest)) = line.split_once(':') {
            if let Some(kb) = rest.split_whitespace().next().and_then(|n| n.parse::<u64>().ok()) {
                kv.insert(k.trim(), kb * 1024);
            }
        }
    }
    let total = kv.get("MemTotal").copied().unwrap_or(0);
    let avail = kv.get("MemAvailable").copied().unwrap_or_else(|| kv.get("MemFree").copied().unwrap_or(0));
    let buffers = kv.get("Buffers").copied().unwrap_or(0);
    let cached = kv.get("Cached").copied().unwrap_or(0);
    let swap_total = kv.get("SwapTotal").copied().unwrap_or(0);
    let swap_free = kv.get("SwapFree").copied().unwrap_or(0);
    MemorySnapshot {
        total_bytes: total,
        used_bytes: total.saturating_sub(avail),
        cached_bytes: cached,
        buffers_bytes: buffers,
        available_bytes: avail,
        swap_total_bytes: swap_total,
        swap_used_bytes: swap_total.saturating_sub(swap_free),
    }
}

/// Parses `df -B1 -P` POSIX output.
pub fn parse_df_posix(raw: &str) -> Vec<DiskMount> {
    let mut out = Vec::new();
    for line in raw.lines().skip(1) {
        let p: Vec<&str> = line.split_whitespace().collect();
        if p.len() < 6 {
            continue;
        }
        let fs = p[0];
        if fs == "tmpfs" || fs == "devtmpfs" || fs == "overlay" || fs == "squashfs" {
            continue;
        }
        let Ok(total) = p[1].parse::<u64>() else { continue };
        let Ok(used) = p[2].parse::<u64>() else { continue };
        let Ok(avail) = p[3].parse::<u64>() else { continue };
        let pct = p[4].trim_end_matches('%').parse::<f32>().unwrap_or(0.0);
        out.push(DiskMount {
            filesystem: fs.to_string(),
            mount_point: p[5].to_string(),
            total_bytes: total,
            used_bytes: used,
            avail_bytes: avail,
            percent: pct,
        });
    }
    out
}

pub fn parse_proc_net_dev(
    raw: &str,
    prev: &HashMap<String, (u64, u64)>,
    elapsed_secs: f64,
) -> (Vec<NetInterfaceStat>, HashMap<String, (u64, u64)>) {
    let mut curr = HashMap::new();
    let mut stats = Vec::new();
    let dt = if elapsed_secs > 0.05 { elapsed_secs } else { 1.0 };
    for line in raw.lines().skip(2) {
        let Some((iface, rest)) = line.split_once(':') else { continue };
        let name = iface.trim();
        if name == "lo" || name.is_empty() {
            continue;
        }
        let cols: Vec<u64> = rest.split_whitespace().filter_map(|v| v.parse().ok()).collect();
        if cols.len() < 9 {
            continue;
        }
        let rx = cols[0];
        let tx = cols[8];
        curr.insert(name.to_string(), (rx, tx));
        let (rx_rate, tx_rate) = match prev.get(name) {
            Some(&(prx, ptx)) => (
                rx.saturating_sub(prx) as f64 / dt,
                tx.saturating_sub(ptx) as f64 / dt,
            ),
            None => (0.0, 0.0),
        };
        stats.push(NetInterfaceStat {
            name: name.to_string(),
            rx_bytes: rx,
            tx_bytes: tx,
            rx_bytes_per_sec: rx_rate,
            tx_bytes_per_sec: tx_rate,
        });
    }
    (stats, curr)
}

pub fn parse_ss_tulpn(raw: &str) -> Vec<ListeningPort> {
    let mut out = Vec::new();
    for line in raw.lines().skip(1) {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() < 5 {
            continue;
        }
        let proto = cols[0].to_uppercase();
        let addr_port = cols[4];
        let Some((addr, port_s)) = addr_port.rsplit_once(':') else { continue };
        let Ok(port) = port_s.parse::<u16>() else { continue };
        let proc_raw = cols.get(6).copied().unwrap_or("");
        let process = proc_raw
            .split('"')
            .nth(1)
            .unwrap_or("")
            .to_string();
        out.push(ListeningPort {
            proto,
            local_addr: addr.to_string(),
            port,
            process,
        });
    }
    out.sort_by_key(|p| (p.port, p.proto.clone()));
    out.dedup_by(|a, b| a.port == b.port && a.proto == b.proto && a.local_addr == b.local_addr);
    out
}

pub fn parse_ps_aux(raw: &str) -> Vec<ProcessInfo> {
    let mut out = Vec::new();
    for line in raw.lines().skip(1) {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() < 11 {
            continue;
        }
        let Ok(pid) = cols[1].parse::<u32>() else { continue };
        let cpu = cols[2].parse::<f32>().unwrap_or(0.0);
        let mem = cols[3].parse::<f32>().unwrap_or(0.0);
        let cmd = cols[10..].join(" ");
        out.push(ProcessInfo {
            pid,
            user: cols[0].to_string(),
            cpu_percent: cpu,
            mem_percent: mem,
            command: cmd,
        });
    }
    out
}

/// Parses `systemctl list-units --type=service --all --no-pager --no-legend`.
pub fn parse_systemctl_units(raw: &str) -> Vec<SystemdUnit> {
    let mut out = Vec::new();
    for line in raw.lines() {
        let cleaned = line.trim().trim_start_matches('●').trim();
        let cols: Vec<&str> = cleaned.split_whitespace().collect();
        if cols.len() < 4 || !cols[0].ends_with(".service") {
            continue;
        }
        out.push(SystemdUnit {
            unit: cols[0].to_string(),
            load_state: cols[1].to_string(),
            active_state: cols[2].to_string(),
            sub_state: cols[3].to_string(),
            description: cols[4..].join(" "),
        });
    }
    out
}

/// Parses newline-delimited JSON produced by:
/// `docker ps -a --format '{{json .}}'`
pub fn parse_docker_ps_json(raw: &str) -> Vec<ContainerInfo> {
    let mut out = Vec::new();
    for line in raw.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Ok(v) = serde_json::from_str::<serde_json::Value>(trimmed) else { continue };
        let id = v["ID"].as_str().unwrap_or("").to_string();
        let name = v["Names"].as_str().unwrap_or("").trim_start_matches('/').to_string();
        let image = v["Image"].as_str().unwrap_or("").to_string();
        let state = v["State"].as_str().unwrap_or("").to_ascii_lowercase();
        let status = v["Status"].as_str().unwrap_or("").to_string();
        let ports = v["Ports"].as_str().unwrap_or("").to_string();
        let labels = v["Labels"].as_str().unwrap_or("");
        let compose_project = labels
            .split(',')
            .find_map(|kv| kv.strip_prefix("com.docker.compose.project="))
            .map(|s| s.to_string());
        if !id.is_empty() {
            out.push(ContainerInfo {
                id,
                name,
                image,
                state,
                status,
                ports,
                compose_project,
                cpu_percent: None,
                mem_usage: None,
            });
        }
    }
    out
}

/// Merges `docker stats --no-stream --format '{{json .}}'` into containers.
pub fn merge_docker_stats(containers: &mut [ContainerInfo], stats_raw: &str) {
    let mut by_id: HashMap<String, (String, String)> = HashMap::new();
    for line in stats_raw.lines() {
        let Ok(v) = serde_json::from_str::<serde_json::Value>(line.trim()) else { continue };
        if let Some(id) = v["ID"].as_str() {
            let cpu = v["CPUPerc"].as_str().unwrap_or("0.00%").to_string();
            let mem = v["MemUsage"].as_str().unwrap_or("").to_string();
            by_id.insert(id.chars().take(12).collect(), (cpu, mem));
        }
    }
    for c in containers.iter_mut() {
        let short: String = c.id.chars().take(12).collect();
        if let Some((cpu, mem)) = by_id.get(&short) {
            c.cpu_percent = Some(cpu.clone());
            c.mem_usage = Some(mem.clone());
        }
    }
}

/// Parses `nvidia-smi --query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw --format=csv,noheader,nounits`.
pub fn parse_nvidia_smi(raw: &str) -> Vec<GpuStat> {
    let mut out = Vec::new();
    for line in raw.lines() {
        let cols: Vec<&str> = line.split(',').map(|s| s.trim()).collect();
        if cols.len() < 6 {
            continue;
        }
        out.push(GpuStat {
            name: cols[0].to_string(),
            utilization_percent: cols[1].parse().unwrap_or(0.0),
            vram_used_mb: cols[2].parse().unwrap_or(0),
            vram_total_mb: cols[3].parse().unwrap_or(0),
            temp_c: cols[4].parse().unwrap_or(0),
            power_watts: cols[5].parse().unwrap_or(0.0),
        });
    }
    out
}

pub fn parse_security_posture(raw: &str) -> SecurityPosture {
    let mut p = SecurityPosture {
        permit_root_login: "unknown".into(),
        password_authentication: "unknown".into(),
        ufw_status: "unknown".into(),
        fail2ban_status: "unknown".into(),
        pending_updates: 0,
        recent_failed_logins: 0,
    };
    for line in raw.lines() {
        if let Some((k, v)) = line.split_once('=') {
            match k.trim() {
                "PERMIT_ROOT" => p.permit_root_login = v.trim().to_string(),
                "PASS_AUTH" => p.password_authentication = v.trim().to_string(),
                "UFW" => p.ufw_status = v.trim().to_string(),
                "FAIL2BAN" => p.fail2ban_status = v.trim().to_string(),
                "UPDATES" => p.pending_updates = v.trim().parse().unwrap_or(0),
                "FAILED_LOGINS" => p.recent_failed_logins = v.trim().parse().unwrap_or(0),
                _ => {}
            }
        }
    }
    p
}

/// Imports hosts from standard OpenSSH `~/.ssh/config` text.
pub fn parse_ssh_config(raw: &str) -> Vec<ConnectionProfile> {
    let mut out = Vec::new();
    let mut current: Option<ConnectionProfile> = None;

    for raw_line in raw.lines() {
        let line = raw_line.split('#').next().unwrap_or("").trim();
        if line.is_empty() {
            continue;
        }
        let mut parts = line.split_whitespace();
        let Some(key) = parts.next() else { continue };
        let val = parts.collect::<Vec<_>>().join(" ");
        if val.is_empty() {
            continue;
        }
        match key.to_ascii_lowercase().as_str() {
            "host" => {
                if let Some(p) = current.take() {
                    if !p.host.is_empty() {
                        out.push(p);
                    }
                }
                let alias = val.split_whitespace().next().unwrap_or("");
                if !alias.contains('*') && !alias.contains('?') && !alias.is_empty() {
                    current = Some(ConnectionProfile::new(alias, alias, "root"));
                }
            }
            "hostname" => {
                if let Some(p) = current.as_mut() {
                    p.host = val;
                }
            }
            "user" => {
                if let Some(p) = current.as_mut() {
                    p.username = val;
                }
            }
            "port" => {
                if let Some(p) = current.as_mut() {
                    if let Ok(port) = val.parse::<u16>() {
                        p.port = port;
                    }
                }
            }
            "identityfile" => {
                if let Some(p) = current.as_mut() {
                    p.auth_method = AuthMethod::PrivateKey;
                    p.private_key_path = val.trim_matches('"').to_string();
                }
            }
            _ => {}
        }
    }
    if let Some(p) = current.take() {
        if !p.host.is_empty() {
            out.push(p);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_meminfo_and_df() {
        let mem = parse_proc_meminfo("MemTotal: 12000000 kB\nMemAvailable: 8000000 kB\nBuffers: 100000 kB\nCached: 500000 kB\nSwapTotal: 2000000 kB\nSwapFree: 1500000 kB\n");
        assert_eq!(mem.total_bytes, 12_000_000 * 1024);
        assert_eq!(mem.used_bytes, 4_000_000 * 1024);
        assert_eq!(mem.swap_used_bytes, 500_000 * 1024);

        let df = parse_df_posix("Filesystem 1B-blocks Used Available Use% Mounted on\n/dev/sda1 1000 400 600 40% /\ntmpfs 500 0 500 0% /run\n");
        assert_eq!(df.len(), 1);
        assert_eq!(df[0].mount_point, "/");
        assert_eq!(df[0].percent, 40.0);
    }

    #[test]
    fn parses_docker_and_stats() {
        let ps = r#"{"ID":"abc123def456789","Names":"easyssh-sync","Image":"easyssh:1.0","State":"running","Status":"Up 2d","Ports":"127.0.0.1:8088->8088/tcp","Labels":"com.docker.compose.project=easyssh"}"#;
        let mut c = parse_docker_ps_json(ps);
        assert_eq!(c.len(), 1);
        assert_eq!(c[0].compose_project.as_deref(), Some("easyssh"));
        merge_docker_stats(&mut c, r#"{"ID":"abc123def456","CPUPerc":"1.25%","MemUsage":"42MiB / 11GiB"}"#);
        assert_eq!(c[0].cpu_percent.as_deref(), Some("1.25%"));
    }

    #[test]
    fn parses_ssh_config_aliases_and_skips_wildcards() {
        let cfg = "\nHost *\n  ServerAliveInterval 30\n\nHost oracle\n  HostName 141.148.207.232\n  User ubuntu\n  Port 22\n  IdentityFile ~/.ssh/id_ed25519\n";
        let hosts = parse_ssh_config(cfg);
        assert_eq!(hosts.len(), 1);
        assert_eq!(hosts[0].name, "oracle");
        assert_eq!(hosts[0].host, "141.148.207.232");
        assert_eq!(hosts[0].username, "ubuntu");
        assert_eq!(hosts[0].private_key_path, "~/.ssh/id_ed25519");
    }
}
