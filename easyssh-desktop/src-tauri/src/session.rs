use crate::ssh::{open_authenticated_session, HostKeyPrompt};
use crate::store::AppStore;
use easyssh_core::models::{AuthMethod, HandshakeProgress};
use easyssh_core::shell::{validate_host, validate_port};
use russh::{client, ChannelMsg};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::UdpSocket;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::mpsc;
use uuid::Uuid;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OpenSessionResult {
    pub success: bool,
    pub session_id: Option<String>,
    pub profile_id: String,
    pub rtt_ms: Option<u64>,
    pub steps: Vec<HandshakeProgress>,
    pub error: Option<String>,
    pub host_key_prompt: Option<HostKeyPrompt>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct TerminalDataEvent {
    session_id: String,
    data: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct TerminalExitEvent {
    session_id: String,
    reason: String,
}

enum PtyCommand {
    Write(Vec<u8>),
    Resize(u32, u32),
    Close,
}

pub struct ActiveSession {
    pub profile_id: String,
    pub handle: Arc<tokio::sync::Mutex<client::Handle<crate::ssh::TofuHandler>>>,
    pty_tx: mpsc::Sender<PtyCommand>,
}

#[derive(Default)]
pub struct SessionManager {
    sessions: Mutex<HashMap<String, Arc<ActiveSession>>>,
}

impl SessionManager {
    pub fn get(&self, session_id: &str) -> Option<Arc<ActiveSession>> {
        self.sessions.lock().unwrap().get(session_id).cloned()
    }

    pub async fn open_session(
        &self,
        app: AppHandle,
        store: Arc<AppStore>,
        profile_id: &str,
        trust_host_key: bool,
        cols: u32,
        rows: u32,
    ) -> OpenSessionResult {
        let Some((profile, pwd, pass)) = store.get_profile(profile_id) else {
            return OpenSessionResult {
                success: false,
                session_id: None,
                profile_id: profile_id.to_string(),
                rtt_ms: None,
                steps: vec![],
                error: Some("Profile not found".into()),
                host_key_prompt: None,
            };
        };

        let mut steps = vec![
            HandshakeProgress {
                step: 1,
                total_steps: 4,
                label: format!("TCP socket ({}:{})", profile.host, profile.port),
                state: "pending".into(),
                elapsed_ms: None,
            },
            HandshakeProgress {
                step: 2,
                total_steps: 4,
                label: "Verify host key (TOFU)".into(),
                state: "pending".into(),
                elapsed_ms: None,
            },
            HandshakeProgress {
                step: 3,
                total_steps: 4,
                label: format!(
                    "Authenticate ({})",
                    if profile.auth_method == AuthMethod::Password {
                        "password"
                    } else {
                        "private key"
                    }
                ),
                state: "pending".into(),
                elapsed_ms: None,
            },
            HandshakeProgress {
                step: 4,
                total_steps: 4,
                label: "Allocate xterm-256color PTY".into(),
                state: "pending".into(),
                elapsed_ms: None,
            },
        ];

        let mut captured_prompt = None;
        let (handle, rtt_ms) = match open_authenticated_session(
            store.clone(),
            &profile,
            pwd,
            pass,
            trust_host_key,
            &mut steps,
            &mut captured_prompt,
        )
        .await
        {
            Ok(res) => res,
            Err(err) => {
                if captured_prompt.is_some() {
                    steps[1].state = "error".into();
                } else if steps.iter().all(|s| s.state != "error") {
                    if let Some(s) = steps.iter_mut().find(|s| s.state == "active" || s.state == "pending") {
                        s.state = "error".into();
                    }
                }
                return OpenSessionResult {
                    success: false,
                    session_id: None,
                    profile_id: profile_id.to_string(),
                    rtt_ms: None,
                    steps,
                    error: Some(err),
                    host_key_prompt: captured_prompt,
                };
            }
        };

        let t4 = Instant::now();
        steps[3].state = "active".into();
        let mut channel = match handle.channel_open_session().await {
            Ok(ch) => ch,
            Err(e) => {
                steps[3].state = "error".into();
                return OpenSessionResult {
                    success: false,
                    session_id: None,
                    profile_id: profile_id.to_string(),
                    rtt_ms: None,
                    steps,
                    error: Some(format!("Failed opening shell channel: {e}")),
                    host_key_prompt: None,
                };
            }
        };

        let c = cols.clamp(20, 500);
        let r = rows.clamp(5, 200);
        if let Err(e) = channel
            .request_pty(false, "xterm-256color", c, r, c * 8, r * 16, &[])
            .await
        {
            steps[3].state = "error".into();
            return OpenSessionResult {
                success: false,
                session_id: None,
                profile_id: profile_id.to_string(),
                rtt_ms: None,
                steps,
                error: Some(format!("PTY request failed: {e}")),
                host_key_prompt: None,
            };
        }
        if let Err(e) = channel.request_shell(false).await {
            steps[3].state = "error".into();
            return OpenSessionResult {
                success: false,
                session_id: None,
                profile_id: profile_id.to_string(),
                rtt_ms: None,
                steps,
                error: Some(format!("Shell start failed: {e}")),
                host_key_prompt: None,
            };
        }

        steps[3].state = "done".into();
        steps[3].elapsed_ms = Some(t4.elapsed().as_millis() as u64);
        let _ = store.mark_connected(profile_id);

        let session_id = Uuid::new_v4().to_string();
        let (pty_tx, mut pty_rx) = mpsc::channel::<PtyCommand>(256);
        let active = Arc::new(ActiveSession {
            profile_id: profile_id.to_string(),
            handle: Arc::new(tokio::sync::Mutex::new(handle)),
            pty_tx,
        });
        self.sessions
            .lock()
            .unwrap()
            .insert(session_id.clone(), active);

        let sid_task = session_id.clone();
        tokio::spawn(async move {
            let exit_reason: String;
            loop {
                tokio::select! {
                    maybe_cmd = pty_rx.recv() => {
                        match maybe_cmd {
                            Some(PtyCommand::Write(bytes)) => {
                                if channel.data(&bytes[..]).await.is_err() {
                                    exit_reason = "Write error".into();
                                    break;
                                }
                            }
                            Some(PtyCommand::Resize(nc, nr)) => {
                                let _ = channel.window_change(nc.clamp(20, 500), nr.clamp(5, 200), nc * 8, nr * 16).await;
                            }
                            Some(PtyCommand::Close) | None => {
                                let _ = channel.close().await;
                                exit_reason = "Closed by user".into();
                                break;
                            }
                        }
                    }
                    maybe_msg = channel.wait() => {
                        match maybe_msg {
                            Some(ChannelMsg::Data { data }) | Some(ChannelMsg::ExtendedData { data, .. }) => {
                                let text = String::from_utf8_lossy(&data).to_string();
                                let _ = app.emit("terminal-data", TerminalDataEvent {
                                    session_id: sid_task.clone(),
                                    data: text,
                                });
                            }
                            Some(ChannelMsg::Eof) => {
                                exit_reason = "Remote shell closed (EOF)".into();
                                break;
                            }
                            Some(ChannelMsg::Close) => {
                                exit_reason = "SSH channel closed by remote host (service restart or logout)".into();
                                break;
                            }
                            None => {
                                exit_reason = "SSH connection dropped by remote host".into();
                                break;
                            }
                            _ => {}
                        }
                    }
                }
            }
            let _ = app.emit(
                "terminal-exit",
                TerminalExitEvent {
                    session_id: sid_task,
                    reason: exit_reason,
                },
            );
        });

        OpenSessionResult {
            success: true,
            session_id: Some(session_id),
            profile_id: profile_id.to_string(),
            rtt_ms: Some(rtt_ms),
            steps,
            error: None,
            host_key_prompt: None,
        }
    }

    pub async fn write(&self, session_id: &str, data: String) -> Result<(), String> {
        let sess = self
            .get(session_id)
            .ok_or_else(|| "Session not found".to_string())?;
        sess.pty_tx
            .send(PtyCommand::Write(data.into_bytes()))
            .await
            .map_err(|_| "Session input closed".to_string())
    }

    pub async fn resize(&self, session_id: &str, cols: u32, rows: u32) -> Result<(), String> {
        let sess = self
            .get(session_id)
            .ok_or_else(|| "Session not found".to_string())?;
        sess.pty_tx
            .send(PtyCommand::Resize(cols, rows))
            .await
            .map_err(|_| "Session resize failed".to_string())
    }

    pub async fn close(&self, session_id: &str) -> Result<(), String> {
        let removed = self.sessions.lock().unwrap().remove(session_id);
        if let Some(sess) = removed {
            let _ = sess.pty_tx.send(PtyCommand::Close).await;
            let guard = sess.handle.lock().await;
            let _ = guard
                .disconnect(russh::Disconnect::ByApplication, "", "en")
                .await;
        }
        Ok(())
    }

    /// Runs an isolated command on an existing session's SSH transport without disturbing the PTY.
    pub async fn exec_command(&self, session_id: &str, command: &str, timeout_secs: u64) -> Result<String, String> {
        let sess = self
            .get(session_id)
            .ok_or_else(|| "Session not found".to_string())?;
        let mut ch = {
            let guard = sess.handle.lock().await;
            guard
                .channel_open_session()
                .await
                .map_err(|e| format!("Failed opening exec channel: {e}"))?
        };
        ch.exec(true, command)
            .await
            .map_err(|e| format!("Exec failed: {e}"))?;
        let mut out = Vec::new();
        let fut = async {
            while let Some(msg) = ch.wait().await {
                match msg {
                    ChannelMsg::Data { data } | ChannelMsg::ExtendedData { data, .. } => {
                        out.extend_from_slice(&data);
                    }
                    ChannelMsg::Close | ChannelMsg::Eof => break,
                    _ => {}
                }
            }
        };
        tokio::time::timeout(Duration::from_secs(timeout_secs), fut)
            .await
            .map_err(|_| "Command timed out".to_string())?;
        Ok(String::from_utf8_lossy(&out).to_string())
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiagnosticsResult {
    pub host: String,
    pub port: u16,
    pub tcp_reachable: bool,
    pub latency_ms: Option<u64>,
    pub ssh_banner: Option<String>,
    pub error: Option<String>,
}

/// Zero-auth TCP/banner diagnostics (never triggers Fail2Ban auth counters).
pub async fn diagnose_host(host: &str, port: u16) -> DiagnosticsResult {
    if let Err(e) = validate_host(host) {
        return DiagnosticsResult {
            host: host.to_string(),
            port,
            tcp_reachable: false,
            latency_ms: None,
            ssh_banner: None,
            error: Some(e.to_string()),
        };
    }
    if let Err(e) = validate_port(port) {
        return DiagnosticsResult {
            host: host.to_string(),
            port,
            tcp_reachable: false,
            latency_ms: None,
            ssh_banner: None,
            error: Some(e.to_string()),
        };
    }
    let t0 = Instant::now();
    match tokio::time::timeout(Duration::from_secs(6), TcpStream::connect((host, port))).await {
        Ok(Ok(mut stream)) => {
            let latency_ms = t0.elapsed().as_millis() as u64;
            let mut buf = [0u8; 256];
            let banner = match tokio::time::timeout(Duration::from_secs(3), stream.read(&mut buf)).await {
                Ok(Ok(n)) if n > 0 => Some(
                    String::from_utf8_lossy(&buf[..n])
                        .lines()
                        .next()
                        .unwrap_or("")
                        .trim()
                        .to_string(),
                ),
                _ => None,
            };
            let _ = stream.shutdown().await;
            DiagnosticsResult {
                host: host.to_string(),
                port,
                tcp_reachable: true,
                latency_ms: Some(latency_ms),
                ssh_banner: banner,
                error: None,
            }
        }
        Ok(Err(e)) => DiagnosticsResult {
            host: host.to_string(),
            port,
            tcp_reachable: false,
            latency_ms: None,
            ssh_banner: None,
            error: Some(e.to_string()),
        },
        Err(_) => DiagnosticsResult {
            host: host.to_string(),
            port,
            tcp_reachable: false,
            latency_ms: None,
            ssh_banner: None,
            error: Some("TCP connection timed out after 6s".to_string()),
        },
    }
}

/// Sends a Wake-on-LAN UDP magic packet to `broadcast_ip:9`.
pub fn send_wol(mac_address: &str, broadcast_ip: Option<&str>) -> Result<String, String> {
    let hex: String = mac_address.chars().filter(|c| c.is_ascii_hexdigit()).collect();
    if hex.len() != 12 {
        return Err("MAC address must contain exactly 12 hex digits".to_string());
    }
    let mut mac = [0u8; 6];
    for i in 0..6 {
        mac[i] = u8::from_str_radix(&hex[i * 2..i * 2 + 2], 16)
            .map_err(|_| "Invalid MAC hex byte".to_string())?;
    }
    let mut packet = vec![0xFFu8; 6];
    for _ in 0..16 {
        packet.extend_from_slice(&mac);
    }
    let target = format!("{}:9", broadcast_ip.unwrap_or("255.255.255.255"));
    let sock = UdpSocket::bind("0.0.0.0:0").map_err(|e| format!("UDP bind failed: {e}"))?;
    sock.set_broadcast(true).map_err(|e| format!("UDP broadcast failed: {e}"))?;
    sock.send_to(&packet, &target).map_err(|e| format!("WOL send failed: {e}"))?;
    Ok(format!("Sent Wake-on-LAN magic packet for {mac_address} to {target}"))
}

pub fn save_transcript(base_dir: &std::path::Path, filename: &str, content: &str) -> Result<String, String> {
    let safe: String = filename
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_' || *c == '.')
        .collect();
    let name = if safe.is_empty() {
        format!("session-{}.log", chrono::Utc::now().timestamp())
    } else {
        safe
    };
    let dir = base_dir.join("transcripts");
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let path = dir.join(name);
    std::fs::write(&path, content).map_err(|e| e.to_string())?;
    Ok(path.display().to_string())
}
