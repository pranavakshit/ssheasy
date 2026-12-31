use crate::session::SessionManager;
use serde::Serialize;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use tokio::net::TcpListener;
use tokio::sync::oneshot;
use uuid::Uuid;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ActiveTunnelInfo {
    pub tunnel_id: String,
    pub session_id: String,
    pub bind_addr: String,
    pub local_port: u16,
    pub remote_host: String,
    pub remote_port: u16,
}

struct RunningTunnel {
    info: ActiveTunnelInfo,
    stop_tx: oneshot::Sender<()>,
}

#[derive(Default)]
pub struct TunnelManager {
    tunnels: Mutex<HashMap<String, RunningTunnel>>,
}

impl TunnelManager {
    pub fn list(&self) -> Vec<ActiveTunnelInfo> {
        self.tunnels.lock().unwrap().values().map(|t| t.info.clone()).collect()
    }

    pub async fn start_local_forward(
        &self,
        sessions: Arc<SessionManager>,
        session_id: &str,
        bind_host: &str,
        local_port: u16,
        remote_host: &str,
        remote_port: u16,
    ) -> Result<ActiveTunnelInfo, String> {
        let _ = sessions
            .get(session_id)
            .ok_or_else(|| "Session not found".to_string())?;
        let bind = if bind_host.trim().is_empty() {
            "127.0.0.1"
        } else {
            bind_host.trim()
        };
        // Reuse healthy loopback forward for identical (session_id, remote_host, remote_port) when ephemeral port requested
        if local_port == 0 {
            let existing = {
                let map = self.tunnels.lock().unwrap();
                map.values()
                    .find(|t| {
                        t.info.session_id == session_id
                            && t.info.bind_addr == bind
                            && t.info.remote_host == remote_host
                            && t.info.remote_port == remote_port
                    })
                    .map(|t| t.info.clone())
            };
            if let Some(info) = existing {
                if tokio::net::TcpStream::connect((info.bind_addr.as_str(), info.local_port))
                    .await
                    .is_ok()
                {
                    return Ok(info);
                }
            }
        }
        let listener = TcpListener::bind((bind, local_port))
            .await
            .map_err(|e| format!("Failed binding {bind}:{local_port}: {e}"))?;
        let actual_port = listener.local_addr().map_err(|e| e.to_string())?.port();
        let tunnel_id = Uuid::new_v4().to_string();
        let info = ActiveTunnelInfo {
            tunnel_id: tunnel_id.clone(),
            session_id: session_id.to_string(),
            bind_addr: bind.to_string(),
            local_port: actual_port,
            remote_host: remote_host.to_string(),
            remote_port,
        };
        let (stop_tx, mut stop_rx) = oneshot::channel::<()>();
        let sid = session_id.to_string();
        let rhost = remote_host.to_string();

        tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = &mut stop_rx => break,
                    accept_res = listener.accept() => {
                        let Ok((mut tcp, _)) = accept_res else { break };
                        let Some(sess) = sessions.get(&sid) else { break };
                        let rh = rhost.clone();
                        tokio::spawn(async move {
                            let ch_res = {
                                let guard = sess.handle.lock().await;
                                guard.channel_open_direct_tcpip(&rh, remote_port as u32, "127.0.0.1", 0).await
                            };
                            if let Ok(ch) = ch_res {
                                let mut stream = ch.into_stream();
                                let _ = tokio::io::copy_bidirectional(&mut tcp, &mut stream).await;
                            }
                        });
                    }
                }
            }
        });

        self.tunnels
            .lock()
            .unwrap()
            .insert(tunnel_id, RunningTunnel { info: info.clone(), stop_tx });
        Ok(info)
    }

    pub fn stop(&self, tunnel_id: &str) -> Result<(), String> {
        if let Some(t) = self.tunnels.lock().unwrap().remove(tunnel_id) {
            let _ = t.stop_tx.send(());
        }
        Ok(())
    }

    pub fn stop_for_session(&self, session_id: &str) {
        let mut map = self.tunnels.lock().unwrap();
        let ids: Vec<String> = map
            .iter()
            .filter(|(_, t)| t.info.session_id == session_id)
            .map(|(id, _)| id.clone())
            .collect();
        for id in ids {
            if let Some(t) = map.remove(&id) {
                let _ = t.stop_tx.send(());
            }
        }
    }
}

#[derive(Debug, Clone, serde::Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct RdpLaunchOptions {
    pub username: Option<String>,
    #[serde(default = "default_true_rd")]
    pub dynamic_resize: bool,
    #[serde(default = "default_true_rd")]
    pub clipboard: bool,
    #[serde(default = "default_true_rd")]
    pub audio: bool,
    #[serde(default)]
    pub mic: bool,
    #[serde(default)]
    pub drive_path: Option<String>,
    #[serde(default)]
    pub multi_mon: bool,
    #[serde(default)]
    pub quality: Option<String>, // "best" | "balanced" | "low"
}

fn default_true_rd() -> bool {
    true
}

#[cfg(windows)]
pub fn launch_remote_desktop(local_port: u16, opts: RdpLaunchOptions) -> Result<String, String> {
    let user = opts.username.unwrap_or_default();
    let bpp = match opts.quality.as_deref() {
        Some("low") => 16,
        _ => 32,
    };
    let mut lines = vec![
        format!("full address:s:127.0.0.1:{local_port}"),
        format!("username:s:{user}"),
        "screen mode id:i:2".to_string(),
        "smart sizing:i:1".to_string(),
        format!("dynamic resolution:i:{}", if opts.dynamic_resize { 1 } else { 0 }),
        format!("redirectclipboard:i:{}", if opts.clipboard { 1 } else { 0 }),
        format!("audiomode:i:{}", if opts.audio { 0 } else { 2 }),
        format!("audiocapturemode:i:{}", if opts.mic { 1 } else { 0 }),
        format!("use multimon:i:{}", if opts.multi_mon { 1 } else { 0 }),
        format!("session bpp:i:{bpp}"),
        "authentication level:i:0".to_string(),
    ];
    if let Some(dp) = opts.drive_path.as_deref().filter(|s| !s.trim().is_empty()) {
        lines.push(format!("drivestoredirect:s:{dp}"));
    }
    let tmp = std::env::temp_dir().join(format!("easyssh-{local_port}.rdp"));
    let written = std::fs::write(&tmp, lines.join("\r\n")).is_ok();
    let spawn_res = if written {
        std::process::Command::new("mstsc.exe")
            .arg(&tmp)
            .spawn()
    } else {
        std::process::Command::new("mstsc.exe")
            .arg(format!("/v:127.0.0.1:{local_port}"))
            .spawn()
    };
    spawn_res.map_err(|e| format!("Failed launching mstsc.exe: {e}"))?;
    Ok("mstsc.exe".to_string())
}

#[cfg(target_os = "linux")]
pub fn launch_remote_desktop(local_port: u16, opts: RdpLaunchOptions) -> Result<String, String> {
    let target = format!("127.0.0.1:{local_port}");
    let user = opts.username.unwrap_or_default();
    let has = |bin: &str| {
        std::process::Command::new("sh")
            .arg("-c")
            .arg(format!("command -v {bin} >/dev/null 2>&1"))
            .status()
            .map(|s| s.success())
            .unwrap_or(false)
    };
    for bin in ["xfreerdp3", "xfreerdp"] {
        if has(bin) {
            let mut cmd = std::process::Command::new(bin);
            cmd.arg(format!("/v:{target}")).arg("/cert:ignore");
            if !user.is_empty() {
                cmd.arg(format!("/u:{user}"));
            }
            if opts.dynamic_resize {
                cmd.arg("/dynamic-resolution");
            }
            if opts.clipboard {
                cmd.arg("+clipboard");
            }
            if opts.audio {
                cmd.arg("/sound:sys:pulse");
            }
            if opts.mic {
                cmd.arg("/microphone:sys:pulse");
            }
            if opts.multi_mon {
                cmd.arg("/multimon");
            }
            if let Some(dp) = opts.drive_path.as_deref().filter(|s| !s.trim().is_empty()) {
                cmd.arg(format!("/drive:EasySSH,{dp}"));
            }
            cmd.spawn().map_err(|e| format!("Failed launching {bin}: {e}"))?;
            return Ok(bin.to_string());
        }
    }
    if has("remmina") {
        std::process::Command::new("remmina")
            .args(["-c", &format!("rdp://{target}")])
            .spawn()
            .map_err(|e| format!("Failed launching remmina: {e}"))?;
        return Ok("remmina".to_string());
    }
    if has("rdesktop") {
        let mut cmd = std::process::Command::new("rdesktop");
        if !user.is_empty() {
            cmd.arg("-u").arg(&user);
        }
        cmd.arg(&target).spawn().map_err(|e| format!("Failed launching rdesktop: {e}"))?;
        return Ok("rdesktop".to_string());
    }
    Err(format!(
        "No Linux RDP client found on this system. Install FreeRDP or Remmina (e.g. `sudo apt install freerdp3-x11` or `sudo dnf install freerdp`), or connect any RDP client to {target}."
    ))
}

#[cfg(not(any(windows, target_os = "linux")))]
pub fn launch_remote_desktop(local_port: u16, _opts: RdpLaunchOptions) -> Result<String, String> {
    Err(format!("Native RDP launch is supported on Windows and Linux Desktop (tunnel ready on 127.0.0.1:{local_port})."))
}

pub fn launch_mstsc(local_port: u16) -> Result<(), String> {
    launch_remote_desktop(local_port, RdpLaunchOptions::default()).map(|_| ())
}
