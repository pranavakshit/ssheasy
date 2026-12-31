use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AuthMethod {
    Password,
    PrivateKey,
}

pub const BUILTIN_ENV_TAGS: [&str; 4] = ["none", "dev", "staging", "prod"];
pub const MAX_CUSTOM_ENV_TAGS: usize = 8;
pub const ALLOWED_AUTO_DISCONNECT_MINS: [u32; 9] = [0, 5, 10, 15, 30, 60, 120, 240, 480];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CustomTagColor {
    Aqua,
    Cyan,
    Blue,
    Indigo,
    Violet,
    Plum,
    Orchid,
    Pink,
}

impl CustomTagColor {
    pub const ALL: [CustomTagColor; 8] = [
        CustomTagColor::Aqua,
        CustomTagColor::Cyan,
        CustomTagColor::Blue,
        CustomTagColor::Indigo,
        CustomTagColor::Violet,
        CustomTagColor::Plum,
        CustomTagColor::Orchid,
        CustomTagColor::Pink,
    ];

    pub fn as_str(self) -> &'static str {
        match self {
            CustomTagColor::Aqua => "aqua",
            CustomTagColor::Cyan => "cyan",
            CustomTagColor::Blue => "blue",
            CustomTagColor::Indigo => "indigo",
            CustomTagColor::Violet => "violet",
            CustomTagColor::Plum => "plum",
            CustomTagColor::Orchid => "orchid",
            CustomTagColor::Pink => "pink",
        }
    }

    pub fn parse_strict(raw: &str) -> Result<Self, String> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "aqua" => Ok(Self::Aqua),
            "cyan" => Ok(Self::Cyan),
            "blue" => Ok(Self::Blue),
            "indigo" => Ok(Self::Indigo),
            "violet" => Ok(Self::Violet),
            "plum" => Ok(Self::Plum),
            "orchid" => Ok(Self::Orchid),
            "pink" => Ok(Self::Pink),
            _ => Err("Invalid swatch color ID. Use one of the 8 preset swatches (aqua, cyan, blue, indigo, violet, plum, orchid, pink).".to_string()),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CustomEnvTag {
    pub name: String,
    pub color: CustomTagColor,
}

/// Validates and normalizes a custom environment tag name (1–24 chars `[A-Za-z0-9 _-]`, lowercase wire ID).
pub fn normalize_custom_env_tag(raw: &str) -> Result<String, String> {
    let collapsed = raw.split_whitespace().collect::<Vec<_>>().join(" ");
    let trimmed = collapsed.trim();
    if trimmed.is_empty() || trimmed.len() > 24 {
        return Err("Custom tag name must be 1–24 characters.".to_string());
    }
    if !trimmed
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || c == ' ' || c == '_' || c == '-')
    {
        return Err("Custom tag name may only contain letters, numbers, spaces, '_', and '-'.".to_string());
    }
    let lower = trimmed.to_ascii_lowercase();
    if BUILTIN_ENV_TAGS.contains(&lower.as_str()) {
        return Err(format!("'{}' is a reserved built-in tag.", lower.to_ascii_uppercase()));
    }
    Ok(lower)
}

pub fn normalize_env_tag(raw: &str) -> String {
    let collapsed = raw.split_whitespace().collect::<Vec<_>>().join(" ").to_ascii_lowercase();
    if collapsed.is_empty() {
        "none".to_string()
    } else {
        collapsed
    }
}

pub fn validate_custom_env_tags(tags: &[CustomEnvTag]) -> Result<Vec<CustomEnvTag>, String> {
    if tags.len() > MAX_CUSTOM_ENV_TAGS {
        return Err(format!("Maximum of {MAX_CUSTOM_ENV_TAGS} custom environment tags allowed."));
    }
    let mut seen_names = std::collections::HashSet::new();
    let mut seen_colors = std::collections::HashSet::new();
    let mut out = Vec::with_capacity(tags.len());
    for t in tags {
        let name = normalize_custom_env_tag(&t.name)?;
        if !seen_names.insert(name.clone()) {
            return Err(format!("Duplicate custom tag '{}'.", name.to_ascii_uppercase()));
        }
        if !seen_colors.insert(t.color) {
            return Err(format!("Swatch '{}' is already assigned to another custom tag.", t.color.as_str()));
        }
        out.push(CustomEnvTag { name, color: t.color });
    }
    Ok(out)
}

/// Deduplicates custom tags cleanly during cloud merge; if offline edits collided on a color,
/// assigns the first free swatch (or drops excess beyond `MAX_CUSTOM_ENV_TAGS`).
pub fn merge_custom_env_tags(local: &[CustomEnvTag], remote: &[CustomEnvTag]) -> Vec<CustomEnvTag> {
    let mut out: Vec<CustomEnvTag> = Vec::new();
    let mut used_names = std::collections::HashSet::new();
    let mut used_colors = std::collections::HashSet::new();
    for src in local.iter().chain(remote.iter()) {
        if out.len() >= MAX_CUSTOM_ENV_TAGS {
            break;
        }
        let Ok(name) = normalize_custom_env_tag(&src.name) else {
            continue;
        };
        if !used_names.insert(name.clone()) {
            continue;
        }
        let color = if used_colors.insert(src.color) {
            src.color
        } else if let Some(&free) = CustomTagColor::ALL.iter().find(|c| !used_colors.contains(c)) {
            used_colors.insert(free);
            free
        } else {
            break;
        };
        out.push(CustomEnvTag { name, color });
    }
    out
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDesktopPrefs {
    #[serde(default = "default_rd_protocol")]
    pub protocol: String, // "auto" | "rdp" | "vnc"
    #[serde(default = "default_rd_viewer")]
    pub default_viewer: String, // "builtin" | "external"
    #[serde(default = "default_true")]
    pub audio: bool,
    #[serde(default)]
    pub mic: bool,
    #[serde(default = "default_true")]
    pub clipboard: bool,
    #[serde(default)]
    pub drive_share: bool,
    #[serde(default = "default_true")]
    pub dynamic_resize: bool,
    #[serde(default)]
    pub multi_mon: bool,
    #[serde(default)]
    pub view_only: bool,
    #[serde(default = "default_rd_quality")]
    pub quality: String, // "best" | "balanced" | "low"
    #[serde(default = "default_true")]
    pub keep_screen_awake: bool,
    #[serde(default = "default_rd_orientation")]
    pub orientation: String, // "auto" | "landscape" | "portrait"
}

fn default_rd_protocol() -> String { "auto".to_string() }
fn default_rd_viewer() -> String { "builtin".to_string() }
fn default_rd_quality() -> String { "balanced".to_string() }
fn default_rd_orientation() -> String { "auto".to_string() }
fn default_env_tag() -> String { "none".to_string() }

impl Default for RemoteDesktopPrefs {
    fn default() -> Self {
        Self {
            protocol: default_rd_protocol(),
            default_viewer: default_rd_viewer(),
            audio: true,
            mic: false,
            clipboard: true,
            drive_share: false,
            dynamic_resize: true,
            multi_mon: false,
            view_only: false,
            quality: default_rd_quality(),
            keep_screen_awake: true,
            orientation: default_rd_orientation(),
        }
    }
}

/// Legacy enum alias kept only for deserializing older uppercase/lowercase JSON helpers if needed.
pub type EnvTag = String;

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
    #[serde(default = "default_env_tag")]
    pub env_tag: String,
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
    pub remote_desktop: RemoteDesktopPrefs,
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
    pub fn is_prod(&self) -> bool {
        self.env_tag.eq_ignore_ascii_case("prod")
    }

    pub fn new(name: impl Into<String>, host: impl Into<String>, username: impl Into<String>) -> Self {
        Self {
            id: Uuid::new_v4().to_string(),
            name: name.into(),
            host: host.into(),
            port: 22,
            username: username.into(),
            auth_method: AuthMethod::PrivateKey,
            group: String::new(),
            env_tag: default_env_tag(),
            notes: String::new(),
            jump_host_id: None,
            use_sudo_for_ops: false,
            key_id: None,
            private_key_path: String::new(),
            mac_address: None,
            keep_xrdp_running: false,
            remote_desktop: RemoteDesktopPrefs::default(),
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
    #[serde(default)]
    pub app_lock_timeout_secs: u32,
    #[serde(default)]
    pub auto_disconnect_mins: u32,
    #[serde(default = "default_true")]
    pub flag_secure_enabled: bool,
    #[serde(default)]
    pub custom_env_tags: Vec<CustomEnvTag>,
    #[serde(default)]
    pub remote_desktop_defaults: RemoteDesktopPrefs,
    #[serde(default)]
    pub accepted_legal_version: Option<String>,
}

fn default_scrollback() -> u32 { 10_000 }
fn default_monitor_interval() -> u16 { 2 }
fn default_sftp_poll() -> u16 { 3 }
fn default_clipboard_clear() -> u16 { 30 }
fn default_sync_url() -> String { "https://api.pranavakshit.in/easyssh".to_string() }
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
            app_lock_timeout_secs: 0,
            auto_disconnect_mins: 0,
            flag_secure_enabled: true,
            custom_env_tags: Vec::new(),
            remote_desktop_defaults: RemoteDesktopPrefs::default(),
            accepted_legal_version: None,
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
