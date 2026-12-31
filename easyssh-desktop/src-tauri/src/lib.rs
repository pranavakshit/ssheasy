mod app_lock;
mod dpapi;
mod ops;
mod session;
mod sftp;
mod ssh;
mod store;
mod tunnels;
mod vnc_bridge;

use app_lock::LockCapabilities;
use easyssh_core::models::{
    AppPreferences, ConnectionProfile, KnownHostEntry, ProcessInfo, SecurityPosture, SystemdUnit,
    ThemeMode,
};
use easyssh_core::parsers::parse_ssh_config;
use ops::{ContainerListResult, MonitorSnapshot, MonitorState, RemoteDesktopProbe};
use session::{DiagnosticsResult, OpenSessionResult, SessionManager};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use store::{
    AppStore, CloudVaultPreview, DataDirStatus, DesktopSyncStatus, ProfileDraft, RecycleBinItem,
    StoredKeySummary,
};
use tauri::{AppHandle, Emitter, Manager, State, Theme, WindowEvent};
use tunnels::{ActiveTunnelInfo, RdpLaunchOptions, TunnelManager};
use vnc_bridge::{VncBridgeInfo, VncBridgeManager};

static ALLOW_EXIT: AtomicBool = AtomicBool::new(false);

struct AppState {
    store: Arc<AppStore>,
    sessions: Arc<SessionManager>,
    monitor: Arc<MonitorState>,
    tunnels: Arc<TunnelManager>,
    vnc: Arc<VncBridgeManager>,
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
fn restore_profile(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.store.restore_profile(&id)
}

#[tauri::command]
fn purge_profile(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.store.purge_profile(&id)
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
fn restore_key(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.store.restore_key(&id)
}

#[tauri::command]
fn purge_key(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.store.purge_key(&id)
}

#[tauri::command]
fn list_recycle_bin(state: State<'_, AppState>) -> Vec<RecycleBinItem> {
    state.store.list_recycle_bin()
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
fn get_data_dir_status(state: State<'_, AppState>) -> DataDirStatus {
    state.store.data_dir_status()
}

#[tauri::command]
fn pick_data_dir() -> Option<String> {
    rfd::FileDialog::new()
        .set_title("Choose EasySSH Portable Data Folder")
        .pick_folder()
        .map(|p| p.to_string_lossy().to_string())
}

#[tauri::command]
fn configure_data_dir(state: State<'_, AppState>, path: String) -> Result<DataDirStatus, String> {
    state.store.configure_data_dir(&path)
}

#[tauri::command]
fn save_transcript(state: State<'_, AppState>, filename: String, content: String) -> Result<String, String> {
    let base = state.store.active_data_dir();
    session::save_transcript(&base, &filename, &content)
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

#[tauri::command]
async fn monitor_snapshot(
    state: State<'_, AppState>,
    session_id: String,
) -> Result<MonitorSnapshot, String> {
    ops::fetch_monitor_snapshot(state.sessions.clone(), state.monitor.clone(), &session_id).await
}

#[tauri::command]
async fn ops_list_processes(
    state: State<'_, AppState>,
    session_id: String,
) -> Result<Vec<ProcessInfo>, String> {
    ops::list_processes(state.sessions.clone(), &session_id).await
}

#[tauri::command]
async fn ops_kill_process(
    state: State<'_, AppState>,
    session_id: String,
    pid: u32,
    signal: String,
    use_sudo: bool,
) -> Result<(), String> {
    ops::kill_process(state.sessions.clone(), &session_id, pid, &signal, use_sudo).await
}

#[tauri::command]
async fn ops_list_systemd(
    state: State<'_, AppState>,
    session_id: String,
) -> Result<Vec<SystemdUnit>, String> {
    ops::list_systemd_units(state.sessions.clone(), &session_id).await
}

#[tauri::command]
async fn ops_systemd_action(
    state: State<'_, AppState>,
    session_id: String,
    unit: String,
    action: String,
    use_sudo: bool,
) -> Result<(), String> {
    ops::systemd_action(state.sessions.clone(), &session_id, &unit, &action, use_sudo).await
}

#[tauri::command]
async fn ops_fetch_journal(
    state: State<'_, AppState>,
    session_id: String,
    unit: String,
    lines: u32,
    use_sudo: bool,
) -> Result<String, String> {
    ops::fetch_journal(state.sessions.clone(), &session_id, &unit, lines, use_sudo).await
}

#[tauri::command]
async fn ops_security_posture(
    state: State<'_, AppState>,
    session_id: String,
) -> Result<SecurityPosture, String> {
    ops::fetch_security_posture(state.sessions.clone(), &session_id).await
}

#[tauri::command]
async fn docker_list(
    state: State<'_, AppState>,
    session_id: String,
    use_sudo: bool,
) -> Result<ContainerListResult, String> {
    ops::list_containers(state.sessions.clone(), &session_id, use_sudo).await
}

#[tauri::command]
async fn docker_action(
    state: State<'_, AppState>,
    session_id: String,
    runtime: String,
    container_id: String,
    action: String,
    use_sudo: bool,
) -> Result<(), String> {
    ops::container_action(state.sessions.clone(), &session_id, &runtime, &container_id, &action, use_sudo).await
}

#[tauri::command]
async fn docker_logs(
    state: State<'_, AppState>,
    session_id: String,
    runtime: String,
    container_id: String,
    tail: u32,
    use_sudo: bool,
) -> Result<String, String> {
    ops::container_logs(state.sessions.clone(), &session_id, &runtime, &container_id, tail, use_sudo).await
}

#[tauri::command]
async fn docker_inspect(
    state: State<'_, AppState>,
    session_id: String,
    runtime: String,
    container_id: String,
    use_sudo: bool,
) -> Result<String, String> {
    ops::container_inspect(state.sessions.clone(), &session_id, &runtime, &container_id, use_sudo).await
}

#[tauri::command]
async fn docker_images_volumes(
    state: State<'_, AppState>,
    session_id: String,
    runtime: String,
    use_sudo: bool,
) -> Result<(String, String), String> {
    ops::list_images_and_volumes(state.sessions.clone(), &session_id, &runtime, use_sudo).await
}

#[tauri::command]
async fn docker_prune_images(
    state: State<'_, AppState>,
    session_id: String,
    runtime: String,
    use_sudo: bool,
) -> Result<String, String> {
    ops::prune_images(state.sessions.clone(), &session_id, &runtime, use_sudo).await
}

#[tauri::command]
async fn docker_compose_action(
    state: State<'_, AppState>,
    session_id: String,
    project: String,
    action: String,
    use_sudo: bool,
) -> Result<String, String> {
    ops::compose_action(state.sessions.clone(), &session_id, &project, &action, use_sudo).await
}

#[tauri::command]
async fn ops_power_action(
    state: State<'_, AppState>,
    session_id: String,
    action: String,
    use_sudo: bool,
) -> Result<String, String> {
    ops::power_action(state.sessions.clone(), &session_id, &action, use_sudo).await
}

#[tauri::command]
async fn ops_xrdp_status(
    state: State<'_, AppState>,
    session_id: String,
) -> Result<String, String> {
    ops::xrdp_status(state.sessions.clone(), &session_id).await
}

#[tauri::command]
async fn ops_exec_raw(
    state: State<'_, AppState>,
    session_id: String,
    command: String,
) -> Result<String, String> {
    state.sessions.exec_command(&session_id, &command, 60).await
}

#[tauri::command]
async fn start_local_tunnel(
    state: State<'_, AppState>,
    session_id: String,
    bind_host: String,
    local_port: u16,
    remote_host: String,
    remote_port: u16,
) -> Result<ActiveTunnelInfo, String> {
    state
        .tunnels
        .start_local_forward(
            state.sessions.clone(),
            &session_id,
            &bind_host,
            local_port,
            &remote_host,
            remote_port,
        )
        .await
}

#[tauri::command]
fn stop_local_tunnel(state: State<'_, AppState>, tunnel_id: String) -> Result<(), String> {
    state.tunnels.stop(&tunnel_id)
}

#[tauri::command]
fn list_active_tunnels(state: State<'_, AppState>) -> Vec<ActiveTunnelInfo> {
    state.tunnels.list()
}

#[tauri::command]
fn launch_mstsc(local_port: u16) -> Result<(), String> {
    tunnels::launch_mstsc(local_port)
}

#[tauri::command]
async fn rd_probe(state: State<'_, AppState>, session_id: String) -> Result<RemoteDesktopProbe, String> {
    ops::probe_remote_desktop(state.sessions.clone(), &session_id).await
}

#[tauri::command]
async fn rd_run_setup(
    state: State<'_, AppState>,
    session_id: String,
    os_family: String,
) -> Result<String, String> {
    ops::run_remote_desktop_setup(state.sessions.clone(), &session_id, &os_family).await
}

#[tauri::command]
fn rd_launch_client(local_port: u16, opts: RdpLaunchOptions) -> Result<String, String> {
    tunnels::launch_remote_desktop(local_port, opts)
}

#[tauri::command]
async fn vnc_start_bridge(state: State<'_, AppState>, local_port: u16) -> Result<VncBridgeInfo, String> {
    state.vnc.start(local_port).await
}

#[tauri::command]
fn vnc_stop_bridge(state: State<'_, AppState>, bridge_id: String) {
    state.vnc.stop(&bridge_id);
}

#[tauri::command]
fn stop_tunnels_for_session(state: State<'_, AppState>, session_id: String) {
    state.tunnels.stop_for_session(&session_id);
}

#[tauri::command]
fn pick_share_folder() -> Result<Option<String>, String> {
    Ok(rfd::FileDialog::new()
        .set_title("Select or Create Folder to Share with Remote Desktop")
        .pick_folder()
        .map(|p| p.to_string_lossy().to_string()))
}

#[tauri::command]
fn add_custom_env_tag(
    state: State<'_, AppState>,
    name: String,
    color: String,
) -> Result<AppPreferences, String> {
    state.store.add_custom_env_tag(&name, &color)
}

#[tauri::command]
fn delete_custom_env_tag(
    state: State<'_, AppState>,
    name: String,
) -> Result<(AppPreferences, usize), String> {
    state.store.delete_custom_env_tag(&name)
}

#[tauri::command]
fn app_lock_capabilities() -> LockCapabilities {
    app_lock::capabilities()
}

#[tauri::command]
fn app_lock_verify_os(reason: String) -> Result<bool, String> {
    app_lock::verify_os_user(&reason)
}

#[tauri::command]
fn auth_get_tokens(state: State<'_, AppState>) -> store::StoredAuthTokens {
    state.store.get_auth_tokens()
}

#[tauri::command]
fn auth_save_tokens(
    state: State<'_, AppState>,
    refresh_token: Option<String>,
    trusted_device_token: Option<String>,
) -> Result<(), String> {
    state.store.save_auth_tokens(refresh_token, trusted_device_token)
}

#[tauri::command]
fn auth_clear_tokens(state: State<'_, AppState>, clear_trusted_2fa: bool) -> Result<(), String> {
    state.store.clear_refresh_token(clear_trusted_2fa)
}

#[tauri::command]
fn vault_generate_recovery_key() -> String {
    easyssh_core::crypto::generate_recovery_key().to_string()
}

#[tauri::command]
fn vault_export_backup_file(state: State<'_, AppState>, password: String) -> Result<String, String> {
    if password.len() < 8 {
        return Err("Backup passphrase must be at least 8 characters.".to_string());
    }
    let path = rfd::FileDialog::new()
        .set_title("Save Encrypted EasySSH Backup")
        .set_file_name("easyssh-backup.easyssh")
        .add_filter("EasySSH Encrypted Backup", &["easyssh", "json"])
        .save_file()
        .ok_or_else(|| "Export cancelled.".to_string())?;
    let json = state.store.export_backup_envelope_json(&password)?;
    std::fs::write(&path, json).map_err(|e| format!("Failed writing backup: {e}"))?;
    Ok(path.to_string_lossy().to_string())
}

#[tauri::command]
fn vault_import_backup_file(state: State<'_, AppState>, password: String) -> Result<usize, String> {
    let path = rfd::FileDialog::new()
        .set_title("Import Encrypted EasySSH Backup")
        .add_filter("EasySSH Encrypted Backup", &["easyssh", "json"])
        .pick_file()
        .ok_or_else(|| "Import cancelled.".to_string())?;
    let raw = std::fs::read_to_string(&path).map_err(|e| format!("Failed reading backup: {e}"))?;
    state.store.import_backup_envelope_json(&raw, &password)
}

#[tauri::command]
fn vault_prepare_cloud_push(
    state: State<'_, AppState>,
    email: String,
    password: String,
    expected_version: i64,
    recovery_mode: String,
) -> Result<serde_json::Value, String> {
    state
        .store
        .prepare_cloud_push_json(&email, &password, expected_version, &recovery_mode)
}

#[tauri::command]
fn vault_apply_cloud_pull(
    state: State<'_, AppState>,
    ciphertext_b64: String,
    nonce_b64: String,
    kdf_salt_b64: String,
    client_wrapped_dek_b64: String,
    email: String,
    password: String,
) -> Result<usize, String> {
    state.store.apply_cloud_pull_json(
        &ciphertext_b64,
        &nonce_b64,
        &kdf_salt_b64,
        &client_wrapped_dek_b64,
        &email,
        &password,
    )
}

#[tauri::command]
fn sync_get_status(state: State<'_, AppState>) -> Result<DesktopSyncStatus, String> {
    state.store.get_sync_status()
}

#[tauri::command]
fn sync_get_secret(state: State<'_, AppState>) -> Option<String> {
    state.store.get_sync_secret()
}

#[tauri::command]
fn sync_set_secret(
    state: State<'_, AppState>,
    secret: Option<String>,
    tz_name: Option<String>,
) -> Result<(), String> {
    state.store.set_sync_secret(secret, tz_name)
}

#[tauri::command]
fn sync_decrypt_cloud_preview(
    state: State<'_, AppState>,
    ciphertext_b64: String,
    nonce_b64: String,
    kdf_salt_b64: String,
    client_wrapped_dek_b64: String,
    email: String,
    password: String,
    server_updated_at: Option<String>,
) -> Result<CloudVaultPreview, String> {
    state.store.decrypt_cloud_preview_json(
        &ciphertext_b64,
        &nonce_b64,
        &kdf_salt_b64,
        &client_wrapped_dek_b64,
        &email,
        &password,
        server_updated_at.as_deref(),
    )
}

#[tauri::command]
fn sync_apply_cloud_payload(
    state: State<'_, AppState>,
    payload_json: String,
    cloud_version: i64,
) -> Result<usize, String> {
    state.store.replace_with_cloud_vault_json(&payload_json, cloud_version)
}

#[tauri::command]
fn sync_mark_pushed(state: State<'_, AppState>, hash: String, cloud_version: i64) -> Result<(), String> {
    state.store.mark_synced(hash, cloud_version)
}

#[tauri::command]
fn sync_flush_local(state: State<'_, AppState>) -> Result<(), String> {
    state.store.flush()
}

#[tauri::command]
fn confirm_app_exit(app: AppHandle, state: State<'_, AppState>) {
    let _ = state.store.flush();
    ALLOW_EXIT.store(true, Ordering::SeqCst);
    app.exit(0);
}

pub fn run() {
    let store = Arc::new(AppStore::load().expect("failed to initialize EasySSH local store"));
    let sessions = Arc::new(SessionManager::default());
    let monitor = Arc::new(MonitorState::default());
    let tunnels = Arc::new(TunnelManager::default());
    let vnc = Arc::new(VncBridgeManager::default());
    tauri::Builder::default()
        .manage(AppState {
            store,
            sessions,
            monitor,
            tunnels,
            vnc,
        })
        .invoke_handler(tauri::generate_handler![
            list_profiles,
            save_profile,
            delete_profile,
            restore_profile,
            purge_profile,
            list_keys,
            generate_ed25519_key,
            import_key,
            delete_key,
            restore_key,
            purge_key,
            list_recycle_bin,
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
            get_data_dir_status,
            pick_data_dir,
            configure_data_dir,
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
            monitor_snapshot,
            ops_list_processes,
            ops_kill_process,
            ops_list_systemd,
            ops_systemd_action,
            ops_fetch_journal,
            ops_security_posture,
            docker_list,
            docker_action,
            docker_logs,
            docker_inspect,
            docker_images_volumes,
            docker_prune_images,
            docker_compose_action,
            ops_power_action,
            ops_xrdp_status,
            ops_exec_raw,
            start_local_tunnel,
            stop_local_tunnel,
            list_active_tunnels,
            launch_mstsc,
            rd_probe,
            rd_run_setup,
            rd_launch_client,
            vnc_start_bridge,
            vnc_stop_bridge,
            stop_tunnels_for_session,
            pick_share_folder,
            add_custom_env_tag,
            delete_custom_env_tag,
            app_lock_capabilities,
            app_lock_verify_os,
            auth_get_tokens,
            auth_save_tokens,
            auth_clear_tokens,
            vault_generate_recovery_key,
            vault_export_backup_file,
            vault_import_backup_file,
            vault_prepare_cloud_push,
            vault_apply_cloud_pull,
            sync_get_status,
            sync_get_secret,
            sync_set_secret,
            sync_decrypt_cloud_preview,
            sync_apply_cloud_payload,
            sync_mark_pushed,
            sync_flush_local,
            confirm_app_exit,
        ])
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                if !ALLOW_EXIT.load(Ordering::SeqCst) {
                    api.prevent_close();
                    let state = window.state::<AppState>();
                    let _ = state.store.flush();
                    let _ = window.emit("easyssh-exit-requested", ());
                }
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running EasySSH desktop application");
}
