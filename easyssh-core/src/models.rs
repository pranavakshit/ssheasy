use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AuthMethod {
    Password,
    PrivateKey,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum EnvTag {
    Prod,
    Staging,
    #[default]
    Dev,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum ThemeMode {
    #[default]
    System,
    Light,
    Dark,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum RecoveryMode {
    #[default]
    EasyRecovery,
    ZeroKnowledge,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TunnelKind {
    Local,
    Remote,
    DynamicSocks5,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TunnelConfig {
    pub id: String,
    pub profile_id: String,
    pub name: String,
    pub kind: TunnelKind,
    pub bind_host: String,
    pub local_port: u16,
    pub remote_host: String,
    pub remote_port: u16,
    pub auto_start: bool,
    pub updated_at: DateTime<Utc>,
    #[serde(default)]
    pub deleted: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Snippet {
    pub id: String,
    pub title: String,
    pub group: String,
    pub command: String,
    pub updated_at: DateTime<Utc>,
    #[serde(default)]
    pub deleted: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectionProfile {
    pub id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    pub username: String,
    pub auth_method: AuthMethod,
    #[serde(default)]
    pub group: String,
    #[serde(default)]
    pub env_tag: EnvTag,
    #[serde(default)]
    pub notes: String,
    #[serde(default)]
    pub jump_host_id: Option<String>,
    #[serde(default)]
    pub use_sudo_for_ops: bool,
    #[serde(default)]
    pub key_id: Option<String>,
    #[serde(default)]
    pub private_key_path: String,
    #[serde(default)]
    pub mac_address: Option<String>,
    #[serde(default)]
    pub keep_xrdp_running: bool,
    #[serde(default)]
    pub last_connected: Option<DateTime<Utc>>,
    pub updated_at: DateTime<Utc>,
    #[serde(default)]
    pub deleted: bool,
    #[serde(default)]
    pub deleted_at: Option<DateTime<Utc>>,
    #[serde(default)]
    pub purged: bool,
}

impl ConnectionProfile {
    pub fn new(name: impl Into<String>, host: impl Into<String>, username: impl Into<String>) -> Self {
        Self {
            id: Uuid::new_v4().to_string(),
            name: name.into(),
            host: host.into(),
            port: 22,
            username: username.into(),
            auth_method: AuthMethod::PrivateKey,
            group: String::new(),
            env_tag: EnvTag::Dev,
            notes: String::new(),
            jump_host_id: None,
            use_sudo_for_ops: false,
            key_id: None,
            private_key_path: String::new(),
            mac_address: None,
            keep_xrdp_running: false,
            last_connected: None,
            updated_at: Utc::now(),
            deleted: false,
            deleted_at: None,
            purged: false,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StoredKeyBlob {
    pub id: String,
    pub name: String,
    pub key_type: String,
    pub private_pem: String,
    pub public_key: String,
    pub passphrase: Option<String>,
    pub updated_at: DateTime<Utc>,
    #[serde(default)]
    pub deleted: bool,
    #[serde(default)]
    pub deleted_at: Option<DateTime<Utc>>,
    #[serde(default)]
    pub purged: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileSecret {
    pub profile_id: String,
    pub password: Option<String>,
    pub passphrase: Option<String>,
    pub updated_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct KnownHostEntry {
    pub host_key_id: String, // "host:port"
    pub key_type: String,
    pub fingerprint_sha256: String,
    pub first_seen: DateTime<Utc>,
    pub last_seen: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppPreferences {
    #[serde(default)]
    pub theme_mode: ThemeMode,
    #[serde(default = "default_scrollback")]
    pub scrollback_lines: u32,
    #[serde(default = "default_monitor_interval")]
    pub monitor_interval_secs: u16,
    #[serde(default = "default_sftp_poll")]
    pub sftp_poll_secs: u16,
    #[serde(default = "default_clipboard_clear")]
    pub clipboard_clear_secs: u16,
    #[serde(default = "default_sync_url")]
    pub sync_server_url: String,
    #[serde(default)]
    pub biometric_lock_enabled: bool,
    #[serde(default = "default_true")]
    pub flag_secure_enabled: bool,
}

fn default_scrollback() -> u32 { 10_000 }
fn default_monitor_interval() -> u16 { 2 }
fn default_sftp_poll() -> u16 { 3 }
fn default_clipboard_clear() -> u16 { 30 }
fn default_sync_url() -> String { "https://easyssh.pranavakshit.in".to_string() }
fn default_true() -> bool { true }

impl Default for AppPreferences {
    fn default() -> Self {
        Self {
            theme_mode: ThemeMode::System,
            scrollback_lines: default_scrollback(),
            monitor_interval_secs: default_monitor_interval(),
            sftp_poll_secs: default_sftp_poll(),
            clipboard_clear_secs: default_clipboard_clear(),
            sync_server_url: default_sync_url(),
            biometric_lock_enabled: false,
            flag_secure_enabled: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultPayload {
    pub schema_version: u32,
    pub profiles: Vec<ConnectionProfile>,
    pub secrets: Vec<ProfileSecret>,
    pub keys: Vec<StoredKeyBlob>,
    pub known_hosts: Vec<KnownHostEntry>,
    pub tunnels: Vec<TunnelConfig>,
    pub snippets: Vec<Snippet>,
    pub preferences: AppPreferences,
    pub exported_at: DateTime<Utc>,
}

impl Default for VaultPayload {
    fn default() -> Self {
        Self {
            schema_version: 1,
            profiles: Vec::new(),
            secrets: Vec::new(),
            keys: Vec::new(),
            known_hosts: Vec::new(),
            tunnels: Vec::new(),
            snippets: Vec::new(),
            preferences: AppPreferences::default(),
            exported_at: Utc::now(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HandshakeProgress {
    pub step: u8,       // 1..=4
    pub total_steps: u8,
    pub label: String,
    pub state: String,  // "done" | "active" | "pending" | "error"
    pub elapsed_ms: Option<u64>,
}

// ─── Monitoring / Ops Models ───────────────────────────────────────────────

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CpuSnapshot {
    pub total_percent: f32,
    pub per_core_percent: Vec<f32>,
    pub load_1m: f32,
    pub load_5m: f32,
    pub load_15m: f32,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MemorySnapshot {
    pub total_bytes: u64,
    pub used_bytes: u64,
    pub cached_bytes: u64,
    pub buffers_bytes: u64,
    pub available_bytes: u64,
    pub swap_total_bytes: u64,
    pub swap_used_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiskMount {
    pub filesystem: String,
    pub mount_point: String,
    pub total_bytes: u64,
    pub used_bytes: u64,
    pub avail_bytes: u64,
    pub percent: f32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NetInterfaceStat {
    pub name: String,
    pub rx_bytes: u64,
    pub tx_bytes: u64,
    pub rx_bytes_per_sec: f64,
    pub tx_bytes_per_sec: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ListeningPort {
    pub proto: String,
    pub local_addr: String,
    pub port: u16,
    pub process: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GpuStat {
    pub name: String,
    pub utilization_percent: f32,
    pub vram_used_mb: u64,
    pub vram_total_mb: u64,
    pub temp_c: u32,
    pub power_watts: f32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProcessInfo {
    pub pid: u32,
    pub user: String,
    pub cpu_percent: f32,
    pub mem_percent: f32,
    pub command: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemdUnit {
    pub unit: String,
    pub load_state: String,
    pub active_state: String,
    pub sub_state: String,
    pub description: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContainerInfo {
    pub id: String,
    pub name: String,
    pub image: String,
    pub state: String, // running | exited | paused | restarting | created
    pub status: String,
    pub ports: String,
    pub compose_project: Option<String>,
    pub cpu_percent: Option<String>,
    pub mem_usage: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SecurityPosture {
    pub permit_root_login: String,
    pub password_authentication: String,
    pub ufw_status: String,
    pub fail2ban_status: String,
    pub pending_updates: u32,
    pub recent_failed_logins: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteFileEntry {
    pub name: String,
    pub path: String,
    pub is_dir: bool,
    pub is_symlink: bool,
    pub permissions: String,
    pub octal_mode: String,
    pub size: u64,
    pub modified_epoch: i64,
}
