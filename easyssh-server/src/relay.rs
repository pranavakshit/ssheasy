use crate::config::AppConfig;
use crate::crypto::verify_jwt;
use crate::db::Db;
use axum::extract::ws::{Message, WebSocket};
use async_trait::async_trait;
use base64::{engine::general_purpose::{STANDARD as B64, STANDARD_NO_PAD}, Engine};
use easyssh_core::models::RemoteFileEntry;
use easyssh_core::shell::{
    shell_quote, validate_host, validate_octal_mode, validate_port, validate_public_relay_ip,
    validate_remote_path, validate_username,
};
use futures_util::{SinkExt, StreamExt};
use russh::{client, keys::decode_secret_key, keys::key::PrivateKeyWithHashAlg, ChannelMsg};
use russh_keys::ssh_key::Algorithm;
use russh_sftp::client::SftpSession;
use russh_sftp::protocol::FileAttributes;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::mpsc;
use zeroize::Zeroizing;

const MAX_EDIT_BYTES: usize = 2 * 1024 * 1024;
const MAX_SFTP_BYTES: usize = 8 * 1024 * 1024;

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
    SftpList {
        #[serde(rename = "reqId")]
        req_id: String,
        path: String,
    },
    SftpReadText {
        #[serde(rename = "reqId")]
        req_id: String,
        path: String,
    },
    SftpWriteText {
        #[serde(rename = "reqId")]
        req_id: String,
        path: String,
        content: String,
    },
    SftpMkdir {
        #[serde(rename = "reqId")]
        req_id: String,
        path: String,
    },
    SftpRename {
        #[serde(rename = "reqId")]
        req_id: String,
        #[serde(rename = "oldPath")]
        old_path: String,
        #[serde(rename = "newPath")]
        new_path: String,
    },
    SftpDelete {
        #[serde(rename = "reqId")]
        req_id: String,
        path: String,
        #[serde(rename = "isDir")]
        is_dir: bool,
        recursive: bool,
    },
    SftpChmod {
        #[serde(rename = "reqId")]
        req_id: String,
        path: String,
        #[serde(rename = "octalMode")]
        octal_mode: String,
    },
    SftpUploadBytes {
        #[serde(rename = "reqId")]
        req_id: String,
        #[serde(rename = "remotePath")]
        remote_path: String,
        #[serde(rename = "bytesB64")]
        bytes_b64: String,
    },
    SftpDownloadBytes {
        #[serde(rename = "reqId")]
        req_id: String,
        #[serde(rename = "remotePath")]
        remote_path: String,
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
    SftpResult {
        #[serde(rename = "reqId")]
        req_id: String,
        ok: bool,
        #[serde(skip_serializing_if = "Option::is_none")]
        data: Option<serde_json::Value>,
        #[serde(skip_serializing_if = "Option::is_none")]
        error: Option<String>,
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
    db: Db,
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

    // 2. Verify JWT bearer token & active non-deleting user status
    let Ok(claims) = verify_jwt(&access_token, &cfg.jwt_secret) else {
        let _ = out_tx.send(ServerFrame::Error { message: "Unauthorized relay token".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };
    let Ok(Some(user)) = db.get_user_by_id(&claims.sub) else {
        let _ = out_tx.send(ServerFrame::Error { message: "Account not found".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    };
    if user.deletion_scheduled_at.is_some() {
        let _ = out_tx.send(ServerFrame::Error { message: "Account deletion is scheduled — cancel deletion to use SSH relay.".into() }).await;
        drop(out_tx);
        let _ = send_task.await;
        return;
    }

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
    let close_reason: String;
    loop {
        tokio::select! {
            maybe_msg = ch.wait() => {
                match maybe_msg {
                    Some(ChannelMsg::Data { data }) | Some(ChannelMsg::ExtendedData { data, .. }) => {
                        let text = String::from_utf8_lossy(&data).to_string();
                        if out_tx.send(ServerFrame::Data { data: text }).await.is_err() {
                            close_reason = "WebSocket write failed".into();
                            break;
                        }
                    }
                    Some(ChannelMsg::Eof) => {
                        close_reason = "Remote shell closed (EOF)".into();
                        break;
                    }
                    Some(ChannelMsg::Close) => {
                        close_reason = "SSH channel closed by remote host (service restart or logout)".into();
                        break;
                    }
                    None => {
                        close_reason = "SSH connection dropped by remote host".into();
                        break;
                    }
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
                            Ok(ClientFrame::SftpList { req_id, path }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::List { path });
                            }
                            Ok(ClientFrame::SftpReadText { req_id, path }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::ReadText { path });
                            }
                            Ok(ClientFrame::SftpWriteText { req_id, path, content }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::WriteText { path, content });
                            }
                            Ok(ClientFrame::SftpMkdir { req_id, path }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::Mkdir { path });
                            }
                            Ok(ClientFrame::SftpRename { req_id, old_path, new_path }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::Rename { old_path, new_path });
                            }
                            Ok(ClientFrame::SftpDelete { req_id, path, is_dir, recursive }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::Delete { path, is_dir, recursive });
                            }
                            Ok(ClientFrame::SftpChmod { req_id, path, octal_mode }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::Chmod { path, octal_mode });
                            }
                            Ok(ClientFrame::SftpUploadBytes { req_id, remote_path, bytes_b64 }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::UploadBytes { remote_path, bytes_b64 });
                            }
                            Ok(ClientFrame::SftpDownloadBytes { req_id, remote_path }) => {
                                spawn_sftp(shared_handle.clone(), out_tx.clone(), req_id, SftpOp::DownloadBytes { remote_path });
                            }
                            Ok(ClientFrame::Close) => {
                                close_reason = "Closed by user".into();
                                break;
                            }
                            _ => {}
                        }
                    }
                    Some(Ok(Message::Close(_))) => {
                        close_reason = "WebSocket closed by client".into();
                        break;
                    }
                    None => {
                        close_reason = "WebSocket connection lost".into();
                        break;
                    }
                    _ => {}
                }
            }
        }
    }

    let _ = ch.close().await;
    let guard = shared_handle.lock().await;
    let _ = guard.disconnect(russh::Disconnect::ByApplication, "", "en").await;
    let _ = out_tx.send(ServerFrame::Closed { reason: close_reason }).await;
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

enum SftpOp {
    List { path: String },
    ReadText { path: String },
    WriteText { path: String, content: String },
    Mkdir { path: String },
    Rename { old_path: String, new_path: String },
    Delete { path: String, is_dir: bool, recursive: bool },
    Chmod { path: String, octal_mode: String },
    UploadBytes { remote_path: String, bytes_b64: String },
    DownloadBytes { remote_path: String },
}

fn spawn_sftp(
    handle: Arc<tokio::sync::Mutex<client::Handle<RelayTofuHandler>>>,
    tx: mpsc::Sender<ServerFrame>,
    req_id: String,
    op: SftpOp,
) {
    tokio::spawn(async move {
        let frame = match run_sftp_op(&handle, op).await {
            Ok(data) => ServerFrame::SftpResult {
                req_id,
                ok: true,
                data: Some(data),
                error: None,
            },
            Err(err) => ServerFrame::SftpResult {
                req_id,
                ok: false,
                data: None,
                error: Some(err),
            },
        };
        let _ = tx.send(frame).await;
    });
}

async fn open_relay_sftp(
    handle: &Arc<tokio::sync::Mutex<client::Handle<RelayTofuHandler>>>,
) -> Result<SftpSession, String> {
    let ch = {
        let g = handle.lock().await;
        g.channel_open_session().await.map_err(|e| format!("Failed opening SFTP channel: {e}"))?
    };
    ch.request_subsystem(true, "sftp")
        .await
        .map_err(|e| format!("Failed requesting sftp subsystem: {e}"))?;
    SftpSession::new(ch.into_stream())
        .await
        .map_err(|e| format!("SFTP init failed: {e}"))
}

fn format_mode(perms: u32, is_dir: bool, is_link: bool) -> (String, String) {
    let prefix = if is_link { 'l' } else if is_dir { 'd' } else { '-' };
    let bits = [
        (0o400, 'r'), (0o200, 'w'), (0o100, 'x'),
        (0o040, 'r'), (0o020, 'w'), (0o010, 'x'),
        (0o004, 'r'), (0o002, 'w'), (0o001, 'x'),
    ];
    let mut rwx = String::with_capacity(10);
    rwx.push(prefix);
    for (mask, ch) in bits {
        rwx.push(if perms & mask != 0 { ch } else { '-' });
    }
    (rwx, format!("{:03o}", perms & 0o777))
}

fn join_remote(dir: &str, name: &str) -> String {
    if dir == "/" {
        format!("/{name}")
    } else {
        format!("{}/{name}", dir.trim_end_matches('/'))
    }
}

async fn run_sftp_op(
    handle: &Arc<tokio::sync::Mutex<client::Handle<RelayTofuHandler>>>,
    op: SftpOp,
) -> Result<serde_json::Value, String> {
    match op {
        SftpOp::List { path } => {
            let sftp = open_relay_sftp(handle).await?;
            let target = if path.trim().is_empty() || path == "~" { "." } else { path.trim() };
            let resolved = sftp.canonicalize(target).await.map_err(|e| format!("Failed resolving '{target}': {e}"))?;
            let raw = sftp.read_dir(&resolved).await.map_err(|e| format!("Failed listing '{resolved}': {e}"))?;
            let mut entries = Vec::new();
            for e in raw {
                let name = e.file_name();
                if name == "." || name == ".." { continue; }
                let meta = e.metadata();
                let is_dir = meta.is_dir();
                let is_symlink = meta.is_symlink();
                let (permissions, octal_mode) = format_mode(meta.permissions.unwrap_or(0), is_dir, is_symlink);
                entries.push(RemoteFileEntry {
                    path: join_remote(&resolved, &name),
                    name,
                    is_dir,
                    is_symlink,
                    permissions,
                    octal_mode,
                    size: meta.size.unwrap_or(0),
                    modified_epoch: meta.mtime.unwrap_or(0) as i64,
                });
            }
            entries.sort_by(|a, b| b.is_dir.cmp(&a.is_dir).then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase())));
            let _ = sftp.close().await;
            Ok(serde_json::json!({ "resolvedPath": resolved, "entries": entries }))
        }
        SftpOp::ReadText { path } => {
            validate_remote_path(&path).map_err(|e| e.to_string())?;
            let sftp = open_relay_sftp(handle).await?;
            let mut f = sftp.open(&path).await.map_err(|e| format!("Failed opening '{path}': {e}"))?;
            let mut buf = Vec::new();
            let mut chunk = [0u8; 16384];
            loop {
                let n = f.read(&mut chunk).await.map_err(|e| e.to_string())?;
                if n == 0 { break; }
                if buf.len() + n > MAX_EDIT_BYTES {
                    return Err("File exceeds 2 MB inline editor limit — use Download instead.".into());
                }
                buf.extend_from_slice(&chunk[..n]);
            }
            let _ = sftp.close().await;
            let text = String::from_utf8(buf).map_err(|_| "Binary file cannot be opened in text editor.".to_string())?;
            Ok(serde_json::json!(text))
        }
        SftpOp::WriteText { path, content } => {
            validate_remote_path(&path).map_err(|e| e.to_string())?;
            if content.len() > MAX_EDIT_BYTES {
                return Err("Content exceeds 2 MB inline editor limit.".into());
            }
            let sftp = open_relay_sftp(handle).await?;
            let mut f = sftp.create(&path).await.map_err(|e| format!("Failed writing '{path}': {e}"))?;
            f.write_all(content.as_bytes()).await.map_err(|e| e.to_string())?;
            f.flush().await.map_err(|e| e.to_string())?;
            let _ = sftp.close().await;
            Ok(serde_json::Value::Null)
        }
        SftpOp::Mkdir { path } => {
            validate_remote_path(&path).map_err(|e| e.to_string())?;
            let sftp = open_relay_sftp(handle).await?;
            sftp.create_dir(&path).await.map_err(|e| format!("mkdir failed: {e}"))?;
            let _ = sftp.close().await;
            Ok(serde_json::Value::Null)
        }
        SftpOp::Rename { old_path, new_path } => {
            validate_remote_path(&old_path).map_err(|e| e.to_string())?;
            validate_remote_path(&new_path).map_err(|e| e.to_string())?;
            let sftp = open_relay_sftp(handle).await?;
            sftp.rename(&old_path, &new_path).await.map_err(|e| format!("rename failed: {e}"))?;
            let _ = sftp.close().await;
            Ok(serde_json::Value::Null)
        }
        SftpOp::Delete { path, is_dir, recursive } => {
            validate_remote_path(&path).map_err(|e| e.to_string())?;
            if path == "/" || path == "/home" || path == "/root" {
                return Err("Refusing to delete critical root directory.".into());
            }
            if is_dir && recursive {
                let q = shell_quote(&path).map_err(|e| e.to_string())?;
                let _ = exec_isolated(handle, &format!("rm -rf -- {q}")).await?;
                return Ok(serde_json::Value::Null);
            }
            let sftp = open_relay_sftp(handle).await?;
            if is_dir {
                sftp.remove_dir(&path).await.map_err(|e| format!("rmdir failed: {e}"))?;
            } else {
                sftp.remove_file(&path).await.map_err(|e| format!("rm failed: {e}"))?;
            }
            let _ = sftp.close().await;
            Ok(serde_json::Value::Null)
        }
        SftpOp::Chmod { path, octal_mode } => {
            validate_remote_path(&path).map_err(|e| e.to_string())?;
            let mode_s = validate_octal_mode(&octal_mode).map_err(|e| e.to_string())?;
            let mode = u32::from_str_radix(mode_s, 8).map_err(|_| "Invalid octal mode".to_string())?;
            let sftp = open_relay_sftp(handle).await?;
            let attrs = FileAttributes { permissions: Some(mode), ..Default::default() };
            sftp.set_metadata(&path, attrs).await.map_err(|e| format!("chmod failed: {e}"))?;
            let _ = sftp.close().await;
            Ok(serde_json::Value::Null)
        }
        SftpOp::UploadBytes { remote_path, bytes_b64 } => {
            validate_remote_path(&remote_path).map_err(|e| e.to_string())?;
            let raw = B64.decode(&bytes_b64).map_err(|_| "Invalid base64 upload payload".to_string())?;
            if raw.len() > MAX_SFTP_BYTES {
                return Err("Web relay uploads are capped at 8 MB per file — use EasySSH Desktop or Android for larger transfers.".into());
            }
            let sftp = open_relay_sftp(handle).await?;
            let mut f = sftp.create(&remote_path).await.map_err(|e| format!("Upload open failed: {e}"))?;
            f.write_all(&raw).await.map_err(|e| e.to_string())?;
            f.flush().await.map_err(|e| e.to_string())?;
            let _ = sftp.close().await;
            Ok(serde_json::json!(raw.len()))
        }
        SftpOp::DownloadBytes { remote_path } => {
            validate_remote_path(&remote_path).map_err(|e| e.to_string())?;
            let sftp = open_relay_sftp(handle).await?;
            let mut f = sftp.open(&remote_path).await.map_err(|e| format!("Download open failed: {e}"))?;
            let mut buf = Vec::new();
            let mut chunk = [0u8; 32768];
            loop {
                let n = f.read(&mut chunk).await.map_err(|e| e.to_string())?;
                if n == 0 { break; }
                if buf.len() + n > MAX_SFTP_BYTES {
                    return Err("Web relay downloads are capped at 8 MB per file — use EasySSH Desktop or Android for larger transfers.".into());
                }
                buf.extend_from_slice(&chunk[..n]);
            }
            let _ = sftp.close().await;
            Ok(serde_json::json!(B64.encode(&buf)))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_sftp_client_frame() {
        let raw = r#"{"type":"sftp_list","reqId":"r1","path":"/var/log"}"#;
        let parsed: ClientFrame = serde_json::from_str(raw).unwrap();
        assert!(matches!(parsed, ClientFrame::SftpList { req_id, path } if req_id == "r1" && path == "/var/log"));
    }
}

