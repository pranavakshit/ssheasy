mod dpapi;
mod session;
mod sftp;
mod ssh;
mod store;

use easyssh_core::models::{AppPreferences, ConnectionProfile, KnownHostEntry, ThemeMode};
use easyssh_core::parsers::parse_ssh_config;
use session::{DiagnosticsResult, OpenSessionResult, SessionManager};
use std::sync::Arc;
use store::{AppStore, ProfileDraft, StoredKeySummary};
use tauri::{AppHandle, Manager, State, Theme};

struct AppState {
    store: Arc<AppStore>,
    sessions: Arc<SessionManager>,
}

#[tauri::command]
fn list_profiles(state: State<'_, AppState>) -> Vec<ConnectionProfile> {
    state.store.list_profiles()
}

#[tauri::command]
fn save_profile(state: State<'_, AppState>, draft: ProfileDraft) -> Result<ConnectionProfile, String> {
    state.store.save_profile(draft)
}

#[tauri::command]
fn delete_profile(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.store.delete_profile(&id)
}

#[tauri::command]
fn list_keys(state: State<'_, AppState>) -> Vec<StoredKeySummary> {
    state.store.list_keys()
}

#[tauri::command]
fn generate_ed25519_key(
    state: State<'_, AppState>,
    name: String,
    passphrase: Option<String>,
) -> Result<StoredKeySummary, String> {
    let (priv_pem, pub_key) = ssh::generate_ed25519(&name, passphrase.as_deref())?;
    state.store.store_key(name, "ssh-ed25519".to_string(), priv_pem, pub_key, passphrase)
}

#[tauri::command]
fn import_key(
    state: State<'_, AppState>,
    name: String,
    private_pem: String,
    public_key: String,
    passphrase: Option<String>,
) -> Result<StoredKeySummary, String> {
    let key_type = public_key
        .split_whitespace()
        .next()
        .unwrap_or("ssh-key")
        .to_string();
    state.store.store_key(name, key_type, private_pem, public_key, passphrase)
}

#[tauri::command]
fn delete_key(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.store.delete_key(&id)
}

#[tauri::command]
async fn deploy_public_key(
    state: State<'_, AppState>,
    key_id: String,
    profile_id: String,
    password_override: Option<String>,
) -> Result<String, String> {
    ssh::deploy_public_key(state.store.clone(), &key_id, &profile_id, password_override).await
}

#[tauri::command]
fn import_ssh_config(
    state: State<'_, AppState>,
    raw_text: Option<String>,
) -> Result<Vec<ConnectionProfile>, String> {
    let content = match raw_text {
        Some(t) => t,
        None => {
            let path = dirs::home_dir()
                .ok_or_else(|| "Could not locate home directory".to_string())?
                .join(".ssh")
                .join("config");
            std::fs::read_to_string(&path)
                .map_err(|e| format!("Could not read {}: {e}", path.display()))?
        }
    };
    let parsed = parse_ssh_config(&content);
    state.store.save_imported_profiles(parsed)
}

#[tauri::command]
fn list_known_hosts(state: State<'_, AppState>) -> Vec<KnownHostEntry> {
    state.store.list_known_hosts()
}

#[tauri::command]
fn remove_known_host(state: State<'_, AppState>, host_key_id: String) -> Result<(), String> {
    state.store.remove_known_host(&host_key_id)
}

#[tauri::command]
fn get_preferences(state: State<'_, AppState>) -> AppPreferences {
    state.store.get_preferences()
}

#[tauri::command]
fn save_preferences(
    state: State<'_, AppState>,
    prefs: AppPreferences,
) -> Result<AppPreferences, String> {
    state.store.save_preferences(prefs)
}

#[tauri::command]
fn set_window_theme(app: tauri::AppHandle, mode: ThemeMode) -> Result<(), String> {
    if let Some(win) = app.get_webview_window("main") {
        let theme = match mode {
            ThemeMode::Light => Some(Theme::Light),
            ThemeMode::Dark => Some(Theme::Dark),
            ThemeMode::System => None,
        };
        win.set_theme(theme).map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
async fn test_connect(
    state: State<'_, AppState>,
    profile_id: String,
    trust_host_key: bool,
) -> Result<ssh::TestConnectResult, String> {
    Ok(ssh::test_connect(state.store.clone(), &profile_id, trust_host_key).await)
}

#[tauri::command]
async fn open_session(
    app: AppHandle,
    state: State<'_, AppState>,
    profile_id: String,
    trust_host_key: bool,
    cols: u32,
    rows: u32,
) -> Result<OpenSessionResult, String> {
    Ok(state
        .sessions
        .open_session(app, state.store.clone(), &profile_id, trust_host_key, cols, rows)
        .await)
}

#[tauri::command]
async fn terminal_write(
    state: State<'_, AppState>,
    session_id: String,
    data: String,
) -> Result<(), String> {
    state.sessions.write(&session_id, data).await
}

#[tauri::command]
async fn terminal_resize(
    state: State<'_, AppState>,
    session_id: String,
    cols: u32,
    rows: u32,
) -> Result<(), String> {
    state.sessions.resize(&session_id, cols, rows).await
}

#[tauri::command]
async fn close_session(state: State<'_, AppState>, session_id: String) -> Result<(), String> {
    state.sessions.close(&session_id).await
}

#[tauri::command]
async fn diagnose_host(host: String, port: u16) -> Result<DiagnosticsResult, String> {
    Ok(session::diagnose_host(&host, port).await)
}

#[tauri::command]
fn send_wol(mac_address: String, broadcast_ip: Option<String>) -> Result<String, String> {
    session::send_wol(&mac_address, broadcast_ip.as_deref())
}

#[tauri::command]
fn save_transcript(filename: String, content: String) -> Result<String, String> {
    session::save_transcript(&filename, &content)
}

#[tauri::command]
async fn sftp_list(
    state: State<'_, AppState>,
    session_id: String,
    path: String,
) -> Result<sftp::SftpListResult, String> {
    sftp::list_dir(state.sessions.clone(), &session_id, &path).await
}

#[tauri::command]
async fn sftp_read_text(
    state: State<'_, AppState>,
    session_id: String,
    path: String,
) -> Result<String, String> {
    sftp::read_text(state.sessions.clone(), &session_id, &path).await
}

#[tauri::command]
async fn sftp_write_text(
    state: State<'_, AppState>,
    session_id: String,
    path: String,
    content: String,
) -> Result<(), String> {
    sftp::write_text(state.sessions.clone(), &session_id, &path, &content).await
}

#[tauri::command]
async fn sftp_mkdir(
    state: State<'_, AppState>,
    session_id: String,
    path: String,
) -> Result<(), String> {
    sftp::mkdir(state.sessions.clone(), &session_id, &path).await
}

#[tauri::command]
async fn sftp_rename(
    state: State<'_, AppState>,
    session_id: String,
    old_path: String,
    new_path: String,
) -> Result<(), String> {
    sftp::rename(state.sessions.clone(), &session_id, &old_path, &new_path).await
}

#[tauri::command]
async fn sftp_delete(
    state: State<'_, AppState>,
    session_id: String,
    path: String,
    is_dir: bool,
    recursive: bool,
) -> Result<(), String> {
    sftp::delete_entry(state.sessions.clone(), &session_id, &path, is_dir, recursive).await
}

#[tauri::command]
async fn sftp_chmod(
    state: State<'_, AppState>,
    session_id: String,
    path: String,
    octal_mode: String,
) -> Result<(), String> {
    sftp::chmod(state.sessions.clone(), &session_id, &path, &octal_mode).await
}

#[tauri::command]
async fn sftp_upload_bytes(
    state: State<'_, AppState>,
    session_id: String,
    remote_path: String,
    bytes_b64: String,
) -> Result<usize, String> {
    sftp::upload_bytes(state.sessions.clone(), &session_id, &remote_path, &bytes_b64).await
}

#[tauri::command]
async fn sftp_download_bytes(
    state: State<'_, AppState>,
    session_id: String,
    remote_path: String,
) -> Result<String, String> {
    sftp::download_bytes(state.sessions.clone(), &session_id, &remote_path).await
}

pub fn run() {
    let store = Arc::new(AppStore::load().expect("failed to initialize EasySSH local store"));
    let sessions = Arc::new(SessionManager::default());
    tauri::Builder::default()
        .manage(AppState { store, sessions })
        .invoke_handler(tauri::generate_handler![
            list_profiles,
            save_profile,
            delete_profile,
            list_keys,
            generate_ed25519_key,
            import_key,
            delete_key,
            deploy_public_key,
            import_ssh_config,
            list_known_hosts,
            remove_known_host,
            get_preferences,
            save_preferences,
            set_window_theme,
            test_connect,
            open_session,
            terminal_write,
            terminal_resize,
            close_session,
            diagnose_host,
            send_wol,
            save_transcript,
            sftp_list,
            sftp_read_text,
            sftp_write_text,
            sftp_mkdir,
            sftp_rename,
            sftp_delete,
            sftp_chmod,
            sftp_upload_bytes,
            sftp_download_bytes,
        ])
        .run(tauri::generate_context!())
        .expect("error while running EasySSH desktop application");
}
