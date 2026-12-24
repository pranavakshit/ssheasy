use crate::session::SessionManager;
use base64::{engine::general_purpose::STANDARD as B64, Engine};
use easyssh_core::models::RemoteFileEntry;
use easyssh_core::shell::{shell_quote, validate_octal_mode, validate_remote_path};
use russh_sftp::client::SftpSession;
use russh_sftp::protocol::FileAttributes;
use serde::Serialize;
use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncWriteExt};

const MAX_EDIT_BYTES: usize = 2 * 1024 * 1024;
const MAX_TRANSFER_BYTES: usize = 64 * 1024 * 1024;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SftpListResult {
    pub resolved_path: String,
    pub entries: Vec<RemoteFileEntry>,
}

async fn open_sftp(sessions: &Arc<SessionManager>, session_id: &str) -> Result<SftpSession, String> {
    let sess = sessions
        .get(session_id)
        .ok_or_else(|| "Session not found".to_string())?;
    let ch = {
        let guard = sess.handle.lock().await;
        guard
            .channel_open_session()
            .await
            .map_err(|e| format!("Failed opening SFTP channel: {e}"))?
    };
    ch.request_subsystem(true, "sftp")
        .await
        .map_err(|e| format!("Failed requesting sftp subsystem: {e}"))?;
    SftpSession::new(ch.into_stream())
        .await
        .map_err(|e| format!("SFTP init failed: {e}"))
}

fn format_mode(perms: u32, is_dir: bool, is_link: bool) -> (String, String) {
    let prefix = if is_link {
        'l'
    } else if is_dir {
        'd'
    } else {
        '-'
    };
    let bits = [
        (0o400, 'r'),
        (0o200, 'w'),
        (0o100, 'x'),
        (0o040, 'r'),
        (0o020, 'w'),
        (0o010, 'x'),
        (0o004, 'r'),
        (0o002, 'w'),
        (0o001, 'x'),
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

pub async fn list_dir(
    sessions: Arc<SessionManager>,
    session_id: &str,
    path: &str,
) -> Result<SftpListResult, String> {
    let sftp = open_sftp(&sessions, session_id).await?;
    let target = if path.trim().is_empty() || path == "~" {
        "."
    } else {
        path.trim()
    };
    let resolved = sftp
        .canonicalize(target)
        .await
        .map_err(|e| format!("Failed resolving path '{target}': {e}"))?;
    let raw_entries = sftp
        .read_dir(&resolved)
        .await
        .map_err(|e| format!("Failed listing '{resolved}': {e}"))?;

    let mut entries = Vec::new();
    for entry in raw_entries {
        let name = entry.file_name();
        if name == "." || name == ".." {
            continue;
        }
        let meta = entry.metadata();
        let is_dir = meta.is_dir();
        let is_symlink = meta.is_symlink();
        let perms = meta.permissions.unwrap_or(0);
        let (permissions, octal_mode) = format_mode(perms, is_dir, is_symlink);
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
    Ok(SftpListResult {
        resolved_path: resolved,
        entries,
    })
}

pub async fn read_text(
    sessions: Arc<SessionManager>,
    session_id: &str,
    path: &str,
) -> Result<String, String> {
    validate_remote_path(path).map_err(|e| e.to_string())?;
    let sftp = open_sftp(&sessions, session_id).await?;
    let mut file = sftp
        .open(path)
        .await
        .map_err(|e| format!("Failed opening '{path}': {e}"))?;
    let mut buf = Vec::new();
    let mut chunk = [0u8; 16384];
    loop {
        let n = file.read(&mut chunk).await.map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        if buf.len() + n > MAX_EDIT_BYTES {
            return Err("File exceeds 2 MB inline editor limit — use Download instead.".to_string());
        }
        buf.extend_from_slice(&chunk[..n]);
    }
    let _ = sftp.close().await;
    String::from_utf8(buf).map_err(|_| "Binary file cannot be opened in text editor.".to_string())
}

pub async fn write_text(
    sessions: Arc<SessionManager>,
    session_id: &str,
    path: &str,
    content: &str,
) -> Result<(), String> {
    validate_remote_path(path).map_err(|e| e.to_string())?;
    if content.len() > MAX_EDIT_BYTES {
        return Err("Content exceeds 2 MB inline editor limit.".to_string());
    }
    let sftp = open_sftp(&sessions, session_id).await?;
    let mut file = sftp
        .create(path)
        .await
        .map_err(|e| format!("Failed writing '{path}': {e}"))?;
    file.write_all(content.as_bytes()).await.map_err(|e| e.to_string())?;
    file.flush().await.map_err(|e| e.to_string())?;
    let _ = sftp.close().await;
    Ok(())
}

pub async fn mkdir(
    sessions: Arc<SessionManager>,
    session_id: &str,
    path: &str,
) -> Result<(), String> {
    validate_remote_path(path).map_err(|e| e.to_string())?;
    let sftp = open_sftp(&sessions, session_id).await?;
    sftp.create_dir(path)
        .await
        .map_err(|e| format!("mkdir failed: {e}"))?;
    let _ = sftp.close().await;
    Ok(())
}

pub async fn rename(
    sessions: Arc<SessionManager>,
    session_id: &str,
    old_path: &str,
    new_path: &str,
) -> Result<(), String> {
    validate_remote_path(old_path).map_err(|e| e.to_string())?;
    validate_remote_path(new_path).map_err(|e| e.to_string())?;
    let sftp = open_sftp(&sessions, session_id).await?;
    sftp.rename(old_path, new_path)
        .await
        .map_err(|e| format!("rename failed: {e}"))?;
    let _ = sftp.close().await;
    Ok(())
}

pub async fn delete_entry(
    sessions: Arc<SessionManager>,
    session_id: &str,
    path: &str,
    is_dir: bool,
    recursive: bool,
) -> Result<(), String> {
    validate_remote_path(path).map_err(|e| e.to_string())?;
    if path == "/" || path == "/home" || path == "/root" {
        return Err("Refusing to delete critical root directory.".to_string());
    }
    if is_dir && recursive {
        let q = shell_quote(path).map_err(|e| e.to_string())?;
        let _ = sessions.exec_command(session_id, &format!("rm -rf -- {q}"), 30).await?;
        return Ok(());
    }
    let sftp = open_sftp(&sessions, session_id).await?;
    if is_dir {
        sftp.remove_dir(path).await.map_err(|e| format!("rmdir failed: {e}"))?;
    } else {
        sftp.remove_file(path).await.map_err(|e| format!("rm failed: {e}"))?;
    }
    let _ = sftp.close().await;
    Ok(())
}

pub async fn chmod(
    sessions: Arc<SessionManager>,
    session_id: &str,
    path: &str,
    octal_mode: &str,
) -> Result<(), String> {
    validate_remote_path(path).map_err(|e| e.to_string())?;
    let mode_str = validate_octal_mode(octal_mode).map_err(|e| e.to_string())?;
    let mode = u32::from_str_radix(mode_str, 8).map_err(|_| "Invalid octal mode".to_string())?;
    let sftp = open_sftp(&sessions, session_id).await?;
    let attrs = FileAttributes {
        permissions: Some(mode),
        ..Default::default()
    };
    sftp.set_metadata(path, attrs)
        .await
        .map_err(|e| format!("chmod failed: {e}"))?;
    let _ = sftp.close().await;
    Ok(())
}

pub async fn upload_bytes(
    sessions: Arc<SessionManager>,
    session_id: &str,
    remote_path: &str,
    bytes_b64: &str,
) -> Result<usize, String> {
    validate_remote_path(remote_path).map_err(|e| e.to_string())?;
    let raw = B64.decode(bytes_b64).map_err(|e| format!("Invalid upload base64: {e}"))?;
    if raw.len() > MAX_TRANSFER_BYTES {
        return Err("Upload exceeds 64 MB direct buffer limit.".to_string());
    }
    let sftp = open_sftp(&sessions, session_id).await?;
    let mut file = sftp
        .create(remote_path)
        .await
        .map_err(|e| format!("Failed creating '{remote_path}': {e}"))?;
    file.write_all(&raw).await.map_err(|e| e.to_string())?;
    file.flush().await.map_err(|e| e.to_string())?;
    let _ = sftp.close().await;
    Ok(raw.len())
}

pub async fn download_bytes(
    sessions: Arc<SessionManager>,
    session_id: &str,
    remote_path: &str,
) -> Result<String, String> {
    validate_remote_path(remote_path).map_err(|e| e.to_string())?;
    let sftp = open_sftp(&sessions, session_id).await?;
    let mut file = sftp
        .open(remote_path)
        .await
        .map_err(|e| format!("Failed opening '{remote_path}': {e}"))?;
    let mut buf = Vec::new();
    let mut chunk = [0u8; 32768];
    loop {
        let n = file.read(&mut chunk).await.map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        if buf.len() + n > MAX_TRANSFER_BYTES {
            return Err("File exceeds 64 MB download buffer limit.".to_string());
        }
        buf.extend_from_slice(&chunk[..n]);
    }
    let _ = sftp.close().await;
    Ok(B64.encode(buf))
}
