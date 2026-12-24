use crate::config::AppConfig;
use crate::crypto::verify_jwt;
use axum::extract::ws::{Message, WebSocket};
use async_trait::async_trait;
use easyssh_core::shell::{validate_host, validate_port, validate_public_relay_ip, validate_username};
use futures_util::{SinkExt, StreamExt};
use russh::{client, keys::decode_secret_key, keys::key::PrivateKeyWithHashAlg, ChannelMsg};
use russh_keys::ssh_key::Algorithm;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use base64::{engine::general_purpose::STANDARD_NO_PAD, Engine};
use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::net::TcpStream;
use tokio::sync::mpsc;
use zeroize::Zeroizing;

#[derive(Default, Clone)]
pub struct RelayCounter {
    per_user: Arc<Mutex<HashMap<String, usize>>>,
}

impl RelayCounter {
    pub fn try_acquire(&self, user_id: &str, cap: usize) -> Option<RelayGuard> {
        let mut map = self.per_user.lock().unwrap();
        let n = map.entry(user_id.to_string()).or_insert(0);
        if *n >= cap {
            return None;
        }
        *n += 1;
        Some(RelayGuard {
            counter: self.clone(),
            user_id: user_id.to_string(),
        })
    }
}

pub struct RelayGuard {
    counter: RelayCounter,
    user_id: String,
}

impl Drop for RelayGuard {
    fn drop(&mut self) {
        let mut map = self.counter.per_user.lock().unwrap();
        if let Some(n) = map.get_mut(&self.user_id) {
            *n = n.saturating_sub(1);
            if *n == 0 {
                map.remove(&self.user_id);
            }
        }
    }
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum ClientFrame {
    Auth {
        #[serde(rename = "accessToken")]
        access_token: String,
        host: String,
        port: u16,
        username: String,
        #[serde(rename = "authMethod")]
        auth_method: String,
        password: Option<String>,
        #[serde(rename = "privateKey")]
        private_key: Option<String>,
        passphrase: Option<String>,
        #[serde(rename = "expectedFingerprint")]
        expected_fingerprint: Option<String>,
        #[serde(rename = "trustHostKey", default)]
        trust_host_key: bool,
        cols: Option<u32>,
        rows: Option<u32>,
    },
    Data {
        data: String,
    },
    Resize {
        cols: u32,
        rows: u32,
    },
    Exec {
        #[serde(rename = "reqId")]
        req_id: String,
        command: String,
    },
    Close,
}

#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum ServerFrame {
    Ready {
        fingerprint: String,
    },
    HostKey {
        fingerprint: String,
        #[serde(rename = "keyType")]
        key_type: String,
    },
    Data {
        data: String,
    },
    ExecResult {
        #[serde(rename = "reqId")]
        req_id: String,
        ok: bool,
        output: String,
    },
    Error {
        message: String,
    },
    Closed {
        reason: String,
    },
}

struct RelayTofuHandler {
    expected_fp: Option<String>,
    trust_presented: bool,
    seen_fp: Arc<Mutex<Option<(String, String)>>>,
}

#[async_trait]
impl client::Handler for RelayTofuHandler {
    type Error = russh::Error;

    async fn check_server_key(
        &mut self,
        server_public_key: &russh::keys::PublicKey,
    ) -> Result<bool, Self::Error> {
        let key_type = server_public_key.algorithm().to_string();
        let fp = format!(
            "SHA256:{}",
            STANDARD_NO_PAD.encode(Sha256::digest(
                server_public_key.to_bytes().map_err(|_| russh::Error::UnknownKey)?
            ))
        );
        *self.seen_fp.lock().unwrap() = Some((key_type, fp.clone()));
        if let Some(exp) = &self.expected_fp {
            return Ok(exp == &fp || self.trust_presented);
        }
        Ok(self.trust_presented)
    }
}

pub async fn handle_relay_socket(
    ws: WebSocket,
    cfg: AppConfig,
    counter: RelayCounter,
) {
    let (mut ws_tx, mut ws_rx) = ws.split();
    let (out_tx, mut out_rx) = mpsc::channel::<ServerFrame>(128);

    let send_task = tokio::spawn(async move {
        let mut ping_interval = tokio::time::interval(Duration::from_secs(25));
        ping_interval.tick().await;
        loop {
            tokio::select! {
                _ = ping_interval.tick() => {
                    if ws_tx.send(Message::Ping(Vec::new())).await.is_err() {
                        break;
                    }
                }
                maybe_frame = out_rx.recv() => {
                    let Some(frame) = maybe_frame else { break };
                    if let Ok(json) = serde_json::to_string(&frame) {
                        if ws_tx.send(Message::Text(json)).await.is_err() {
                            break;
                        }
                    }
                }
            }
        }
    });

    // 1. First frame MUST be Auth JSON (zero credentials in URL query strings!)
    let first_msg = tokio::time::timeout(Duration::from_secs(10), ws_rx.next()).await;
    let Ok(Some(Ok(Message::Text(raw_auth)))) = first_msg else {
        let _ = out_tx.send(ServerFrame::Error { message: "Expected initial auth JSON frame".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };

    let Ok(ClientFrame::Auth {
        access_token,
        host,
        port,
        username,
        auth_method,
        password,
        private_key,
        passphrase,
        expected_fingerprint,
        trust_host_key,
        cols,
        rows,
    }) = serde_json::from_str::<ClientFrame>(&raw_auth)
    else {
        let _ = out_tx.send(ServerFrame::Error { message: "Invalid auth frame".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };

    // 2. Verify JWT bearer token
    let Ok(claims) = verify_jwt(&access_token, &cfg.jwt_secret) else {
        let _ = out_tx.send(ServerFrame::Error { message: "Unauthorized relay token".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };

    // 3. Enforce per-user relay cap (5 concurrent sessions)
    let Some(_guard) = counter.try_acquire(&claims.sub, 5) else {
        let _ = out_tx.send(ServerFrame::Error { message: "Relay session limit reached (max 5)".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };

    // 4. Validate target syntax + DNS-once SSRF defense -> dial exact validated IP
    if validate_host(&host).is_err() || validate_port(port).is_err() || validate_username(&username).is_err() {
        let _ = out_tx.send(ServerFrame::Error { message: "Invalid SSH target parameters".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    }

    let lookup = tokio::net::lookup_host((host.as_str(), port)).await;
    let Ok(addrs) = lookup else {
        let _ = out_tx.send(ServerFrame::Error { message: "DNS resolution failed".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };

    let mut validated_addr: Option<SocketAddr> = None;
    for addr in addrs {
        if let Ok(safe_ip) = validate_public_relay_ip(addr.ip(), false) {
            validated_addr = Some(SocketAddr::new(safe_ip, port));
            break;
        }
    }
    let Some(target_addr) = validated_addr else {
        let _ = out_tx.send(ServerFrame::Error { message: "Target IP is blocked by SSRF policy (private/loopback/link-local targets are not permitted via Web Relay).".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };

    let seen_fp = Arc::new(Mutex::new(None));
    let handler = RelayTofuHandler {
        expected_fp: expected_fingerprint,
        trust_presented: trust_host_key,
        seen_fp: seen_fp.clone(),
    };
    let ssh_cfg = Arc::new(client::Config {
        inactivity_timeout: Some(Duration::from_secs(300)),
        keepalive_interval: Some(Duration::from_secs(20)),
        keepalive_max: 3,
        ..Default::default()
    });

    let tcp = match tokio::time::timeout(Duration::from_secs(10), TcpStream::connect(target_addr)).await {
        Ok(Ok(s)) => s,
        _ => {
            let _ = out_tx.send(ServerFrame::Error { message: "TCP connection to target failed".into() }).await;
            drop(out_tx);
            let _ = send_task.await;
            return;
        }
    };

    let mut handle = match client::connect_stream(ssh_cfg, tcp, handler).await {
        Ok(h) => h,
        Err(_) => {
            let maybe_fp = seen_fp.lock().unwrap().take();
            if let Some((kt, fp)) = maybe_fp {
                let _ = out_tx.send(ServerFrame::HostKey { fingerprint: fp, key_type: kt }).await;
            } else {
                let _ = out_tx.send(ServerFrame::Error { message: "SSH handshake failed".into() }).await;
            }
            drop(out_tx);
            let _ = send_task.await;
            return;
        }
    };

    let fp_out = seen_fp.lock().unwrap().as_ref().map(|x| x.1.clone()).unwrap_or_default();

    // 5. Authenticate & immediately zeroize secrets
    let authed = if auth_method == "password" {
        let z_pwd = Zeroizing::new(password.unwrap_or_default());
        handle.authenticate_password(&username, z_pwd.as_str()).await.unwrap_or(false)
    } else {
        let z_pem = Zeroizing::new(private_key.unwrap_or_default());
        let z_pass = passphrase.map(Zeroizing::new);
        match decode_secret_key(z_pem.as_str(), z_pass.as_deref().map(|s| s.as_str())) {
            Ok(kp) => {
                let ha = match kp.algorithm() {
                    Algorithm::Rsa { .. } => Some(russh::keys::HashAlg::Sha512),
                    _ => None,
                };
                match PrivateKeyWithHashAlg::new(Arc::new(kp), ha) {
                    Ok(wh) => handle.authenticate_publickey(&username, wh).await.unwrap_or(false),
                    Err(_) => false,
                }
            }
            Err(_) => false,
        }
    };

    if !authed {
        let _ = out_tx.send(ServerFrame::Error { message: "SSH authentication rejected".into() }).await;
        let _ = handle.disconnect(russh::Disconnect::ByApplication, "", "en").await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    }

    let mut ch = match handle.channel_open_session().await {
        Ok(c) => c,
        Err(_) => {
            let _ = out_tx.send(ServerFrame::Error { message: "Failed opening PTY channel".into() }).await;
            drop(out_tx);
            let _ = send_task.await;
            return;
        }
    };
    let c = cols.unwrap_or(100).clamp(20, 400);
    let r = rows.unwrap_or(30).clamp(5, 200);
    let _ = ch.request_pty(false, "xterm-256color", c, r, c * 8, r * 16, &[]).await;
    let _ = ch.request_shell(false).await;
    let _ = out_tx.send(ServerFrame::Ready { fingerprint: fp_out }).await;

    let shared_handle = Arc::new(tokio::sync::Mutex::new(handle));
    loop {
        tokio::select! {
            maybe_msg = ch.wait() => {
                match maybe_msg {
                    Some(ChannelMsg::Data { data }) | Some(ChannelMsg::ExtendedData { data, .. }) => {
                        let text = String::from_utf8_lossy(&data).to_string();
                        if out_tx.send(ServerFrame::Data { data: text }).await.is_err() { break; }
                    }
                    Some(ChannelMsg::Close) | Some(ChannelMsg::Eof) | None => break,
                    _ => {}
                }
            }
            maybe_ws = ws_rx.next() => {
                match maybe_ws {
                    Some(Ok(Message::Text(txt))) => {
                        match serde_json::from_str::<ClientFrame>(&txt) {
                            Ok(ClientFrame::Data { data }) => {
                                let _ = ch.data(data.as_bytes()).await;
                            }
                            Ok(ClientFrame::Resize { cols, rows }) => {
                                let _ = ch.window_change(cols.clamp(20, 400), rows.clamp(5, 200), cols * 8, rows * 16).await;
                            }
                            Ok(ClientFrame::Exec { req_id, command }) => {
                                let h_clone = shared_handle.clone();
                                let tx_clone = out_tx.clone();
                                tokio::spawn(async move {
                                    let res = exec_isolated(&h_clone, &command).await;
                                    match res {
                                        Ok(output) => { let _ = tx_clone.send(ServerFrame::ExecResult { req_id, ok: true, output }).await; }
                                        Err(e) => { let _ = tx_clone.send(ServerFrame::ExecResult { req_id, ok: false, output: e }).await; }
                                    }
                                });
                            }
                            Ok(ClientFrame::Close) => break,
                            _ => {}
                        }
                    }
                    Some(Ok(Message::Close(_))) | None => break,
                    _ => {}
                }
            }
        }
    }

    let _ = ch.close().await;
    let guard = shared_handle.lock().await;
    let _ = guard.disconnect(russh::Disconnect::ByApplication, "", "en").await;
    let _ = out_tx.send(ServerFrame::Closed { reason: "Disconnected".into() }).await;
    drop(out_tx);
    let _ = send_task.await;
}

async fn exec_isolated(
    handle: &Arc<tokio::sync::Mutex<client::Handle<RelayTofuHandler>>>,
    command: &str,
) -> Result<String, String> {
    let mut ch = {
        let g = handle.lock().await;
        g.channel_open_session().await.map_err(|e| e.to_string())?
    };
    ch.exec(true, command).await.map_err(|e| e.to_string())?;
    let mut out = Vec::new();
    let _ = tokio::time::timeout(Duration::from_secs(20), async {
        while let Some(msg) = ch.wait().await {
            if let ChannelMsg::Data { data } | ChannelMsg::ExtendedData { data, .. } = msg {
                out.extend_from_slice(&data);
                if out.len() > 2 * 1024 * 1024 { break; }
            }
        }
    }).await;
    Ok(String::from_utf8_lossy(&out).to_string())
}

