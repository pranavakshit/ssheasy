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
}

#[cfg(windows)]
pub fn launch_mstsc(local_port: u16) -> Result<(), String> {
    std::process::Command::new("mstsc.exe")
        .arg(format!("/v:127.0.0.1:{local_port}"))
        .spawn()
        .map_err(|e| format!("Failed launching mstsc.exe: {e}"))?;
    Ok(())
}

#[cfg(not(windows))]
pub fn launch_mstsc(_local_port: u16) -> Result<(), String> {
    Err("mstsc.exe is available on Windows Desktop only.".to_string())
}
