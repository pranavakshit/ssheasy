use crate::dpapi;
use chrono::Utc;
use easyssh_core::known_hosts::KnownHostsStore;
use easyssh_core::models::{
    merge_custom_env_tags, normalize_custom_env_tag, validate_custom_env_tags, AppPreferences,
    ConnectionProfile, CustomEnvTag, CustomTagColor, KnownHostEntry, StoredKeyBlob,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use base64::{engine::general_purpose::{STANDARD as B64, STANDARD_NO_PAD}, Engine};
use easyssh_core::crypto::{
    canonical_vault_hash_from_json, decrypt_aead, derive_master_keys, encrypt_aead,
    export_encrypted_backup, generate_dek, generate_salt, import_encrypted_backup,
    BackupFileEnvelope, CipherBlob, KdfParams,
};
use zeroize::Zeroize;
use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;
use std::sync::Mutex;
use uuid::Uuid;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProtectedSecret {
    password_dpapi: Option<String>,
    passphrase_dpapi: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProtectedKeyRecord {
    id: String,
    name: String,
    key_type: String,
    private_pem_dpapi: String,
    public_key: String,
    passphrase_dpapi: Option<String>,
    warning: Option<String>,
    updated_at: String,
    #[serde(default)]
    deleted: bool,
    #[serde(default)]
    deleted_at: Option<String>,
    #[serde(default)]
    purged: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncMetaState {
    pub last_synced_hash: Option<String>,
    pub last_synced_cloud_version: Option<i64>,
    pub last_synced_at_utc: Option<String>,
    pub local_saved_at_utc: Option<String>,
    pub local_saved_tz_offset_minutes: Option<i32>,
    pub local_saved_tz_name: Option<String>,
    pub local_dirty: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RecycleBinItem {
    pub kind: String, // "profile" | "key"
    pub id: String,
    pub name: String,
    pub detail: String,
    pub deleted_at: String,
    pub days_remaining: i64,
    #[serde(default)]
    pub stage: String, // "recycle_bin" (0..=30d) | "archive" (31..=180d)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultSummaryInfo {
    pub hash: String,
    pub active_hosts: usize,
    pub active_keys: usize,
    pub recycle_bin_count: usize,
    pub saved_at_utc: Option<String>,
    pub saved_tz_offset_minutes: Option<i32>,
    pub saved_tz_name: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopSyncStatus {
    pub has_sync_secret: bool,
    pub meta: SyncMetaState,
    pub local_summary: VaultSummaryInfo,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CloudVaultPreview {
    pub payload_json: String,
    pub summary: VaultSummaryInfo,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StoredKeySummary {
    pub id: String,
    pub name: String,
    pub key_type: String,
    pub public_key: String,
    pub has_passphrase: bool,
    pub fingerprint: String,
    pub warning: Option<String>,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileDraft {
    pub profile: ConnectionProfile,
    pub password: Option<String>,
    pub passphrase: Option<String>,
}

#[derive(Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DiskState {
    profiles: Vec<ConnectionProfile>,
    secrets: HashMap<String, ProtectedSecret>,
    keys: Vec<ProtectedKeyRecord>,
    known_hosts: Vec<KnownHostEntry>,
    preferences: AppPreferences,
    #[serde(default)]
    refresh_token_dpapi: Option<String>,
    #[serde(default)]
    trusted_2fa_token_dpapi: Option<String>,
    #[serde(default)]
    vault_sync_secret_dpapi: Option<String>,
    #[serde(default)]
    sync_meta: SyncMetaState,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StoredAuthTokens {
    pub refresh_token: Option<String>,
    pub trusted_device_token: Option<String>,
}

pub struct AppStore {
    inner: Mutex<StoreInner>,
}

struct StoreInner {
    data_dir: PathBuf,
    path: PathBuf,
    configured: bool,
    state: DiskState,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DataDirStatus {
    pub is_portable: bool,
    pub configured: bool,
    pub data_dir: Option<String>,
    pub default_dir: String,
    pub marker_path: Option<String>,
}

pub fn is_portable_build() -> bool {
    cfg!(feature = "portable")
}

fn exe_dir() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.to_path_buf()))
        .unwrap_or_else(|| PathBuf::from("."))
}

fn portable_marker_primary() -> PathBuf {
    exe_dir().join("easyssh.data-dir.txt")
}

fn portable_marker_fallback() -> PathBuf {
    dirs::data_local_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("EasySSH")
        .join("portable-dir.txt")
}

fn default_portable_dir() -> PathBuf {
    exe_dir().join("EasySSH-Data")
}

fn standard_data_dir() -> PathBuf {
    dirs::config_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("EasySSH")
}

fn read_portable_marker() -> Option<(PathBuf, PathBuf)> {
    for candidate in [portable_marker_primary(), portable_marker_fallback()] {
        if candidate.exists() {
            if let Ok(raw) = fs::read_to_string(&candidate) {
                let trimmed = raw.trim();
                if !trimmed.is_empty() {
                    return Some((PathBuf::from(trimmed), candidate));
                }
            }
        }
    }
    None
}

fn write_portable_marker(dir: &PathBuf) -> Result<PathBuf, String> {
    let content = dir.to_string_lossy().to_string();
    let primary = portable_marker_primary();
    if fs::write(&primary, &content).is_ok() {
        return Ok(primary);
    }
    // Fallback only if the exe sits in a read-only folder (e.g. Program Files)
    let fallback = portable_marker_fallback();
    if let Some(parent) = fallback.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Failed creating marker dir: {e}"))?;
    }
    fs::write(&fallback, &content).map_err(|e| format!("Failed saving portable folder path: {e}"))?;
    Ok(fallback)
}

fn load_disk_state(path: &PathBuf) -> DiskState {
    if path.exists() {
        fs::read_to_string(path)
            .ok()
            .and_then(|raw| serde_json::from_str::<DiskState>(&raw).ok())
            .unwrap_or_default()
    } else {
        DiskState::default()
    }
}

impl AppStore {
    pub fn load() -> Result<Self, String> {
        if is_portable_build() {
            if let Some((dir, _marker)) = read_portable_marker() {
                let _ = fs::create_dir_all(&dir);
                let path = dir.join("vault_local.json");
                let state = load_disk_state(&path);
                return Ok(Self {
                    inner: Mutex::new(StoreInner {
                        data_dir: dir,
                        path,
                        configured: true,
                        state,
                    }),
                });
            }
            // First launch in portable mode: do NOT touch %APPDATA% until user chooses a folder
            let def = default_portable_dir();
            return Ok(Self {
                inner: Mutex::new(StoreInner {
                    path: def.join("vault_local.json"),
                    data_dir: def,
                    configured: false,
                    state: DiskState::default(),
                }),
            });
        }

        let base = standard_data_dir();
        fs::create_dir_all(&base).map_err(|e| format!("Failed creating config dir: {e}"))?;
        let path = base.join("vault_local.json");
        let state = load_disk_state(&path);
        Ok(Self {
            inner: Mutex::new(StoreInner {
                data_dir: base,
                path,
                configured: true,
                state,
            }),
        })
    }

    pub fn data_dir_status(&self) -> DataDirStatus {
        let guard = self.inner.lock().unwrap();
        let marker_path = if is_portable_build() {
            read_portable_marker().map(|(_, m)| m.to_string_lossy().to_string())
        } else {
            None
        };
        DataDirStatus {
            is_portable: is_portable_build(),
            configured: guard.configured,
            data_dir: if guard.configured {
                Some(guard.data_dir.to_string_lossy().to_string())
            } else {
                None
            },
            default_dir: if is_portable_build() {
                default_portable_dir().to_string_lossy().to_string()
            } else {
                standard_data_dir().to_string_lossy().to_string()
            },
            marker_path,
        }
    }

    pub fn configure_data_dir(&self, dir_str: &str) -> Result<DataDirStatus, String> {
        let trimmed = dir_str.trim();
        if trimmed.is_empty() {
            return Err("Folder path cannot be empty.".to_string());
        }
        let dir = PathBuf::from(trimmed);
        fs::create_dir_all(&dir)
            .map_err(|e| format!("Could not create or access folder '{}': {e}", dir.display()))?;
        // Verify folder is writable with a temp probe file
        let probe = dir.join(".easyssh-write-test");
        fs::write(&probe, b"ok")
            .map_err(|e| format!("Folder '{}' is not writable: {e}", dir.display()))?;
        let _ = fs::remove_file(&probe);

        let marker = if is_portable_build() {
            Some(write_portable_marker(&dir)?.to_string_lossy().to_string())
        } else {
            None
        };

        let path = dir.join("vault_local.json");
        let state = load_disk_state(&path);
        let mut guard = self.inner.lock().unwrap();
        guard.data_dir = dir.clone();
        guard.path = path;
        guard.configured = true;
        guard.state = state;

        Ok(DataDirStatus {
            is_portable: is_portable_build(),
            configured: true,
            data_dir: Some(dir.to_string_lossy().to_string()),
            default_dir: if is_portable_build() {
                default_portable_dir().to_string_lossy().to_string()
            } else {
                standard_data_dir().to_string_lossy().to_string()
            },
            marker_path: marker,
        })
    }

    pub fn active_data_dir(&self) -> PathBuf {
        self.inner.lock().unwrap().data_dir.clone()
    }

    fn save_locked(&self, inner: &StoreInner) -> Result<(), String> {
        if !inner.configured {
            return Err("Data folder is not configured yet.".to_string());
        }
        let _ = fs::create_dir_all(&inner.data_dir);
        let json = serde_json::to_string_pretty(&inner.state).map_err(|e| e.to_string())?;
        let tmp = inner.path.with_extension("json.tmp");
        fs::write(&tmp, json).map_err(|e| e.to_string())?;
        fs::rename(&tmp, &inner.path).map_err(|e| e.to_string())
    }

    pub fn flush(&self) -> Result<(), String> {
        let guard = self.inner.lock().unwrap();
        if !guard.configured {
            return Ok(());
        }
        self.save_locked(&guard)
    }

    fn touch_local_change_locked(&self, guard: &mut StoreInner) {
        let now_utc = Utc::now().to_rfc3339();
        let offset_mins = chrono::Local::now().offset().local_minus_utc() / 60;
        guard.state.sync_meta.local_saved_at_utc = Some(now_utc);
        guard.state.sync_meta.local_saved_tz_offset_minutes = Some(offset_mins);
        guard.state.sync_meta.local_dirty = true;
    }

    fn prune_expired_tombstones_locked(&self, guard: &mut StoreInner) {
        // Day 0..=30: Recycle Bin (self-service restore/purge)
        // Day 31..=180: Extended Archive (restore or permanent wipe by request)
        // Day 181+: permanently purged
        let archive_purge_cut = Utc::now() - chrono::Duration::days(180);
        let drop_cut = Utc::now() - chrono::Duration::days(210);
        let mut to_scrub_secrets: Vec<String> = Vec::new();
        guard.state.profiles.retain(|p| {
            if !p.deleted {
                return true;
            }
            let ts = p.deleted_at.unwrap_or(p.updated_at);
            ts > drop_cut
        });
        for p in &mut guard.state.profiles {
            if p.deleted && !p.purged {
                let ts = p.deleted_at.unwrap_or(p.updated_at);
                if ts <= archive_purge_cut {
                    p.purged = true;
                    to_scrub_secrets.push(p.id.clone());
                }
            }
        }
        for id in to_scrub_secrets {
            guard.state.secrets.remove(&id);
        }
        guard.state.keys.retain(|k| {
            if !k.deleted {
                return true;
            }
            let dt = k
                .deleted_at
                .as_deref()
                .or(Some(k.updated_at.as_str()))
                .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
                .map(|d| d.with_timezone(&Utc))
                .unwrap_or_else(Utc::now);
            dt > drop_cut
        });
        for k in &mut guard.state.keys {
            if k.deleted && !k.purged {
                let dt = k
                    .deleted_at
                    .as_deref()
                    .or(Some(k.updated_at.as_str()))
                    .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
                    .map(|d| d.with_timezone(&Utc))
                    .unwrap_or_else(Utc::now);
                if dt <= archive_purge_cut {
                    k.purged = true;
                    k.private_pem_dpapi.clear();
                    k.public_key.clear();
                    k.passphrase_dpapi = None;
                }
            }
        }
    }

    pub fn list_profiles(&self) -> Vec<ConnectionProfile> {
        let guard = self.inner.lock().unwrap();
        let mut out: Vec<_> = guard.state.profiles.iter().filter(|p| !p.deleted).cloned().collect();
        out.sort_by(|a, b| b.last_connected.cmp(&a.last_connected).then_with(|| a.name.cmp(&b.name)));
        out
    }

    pub fn get_profile(&self, id: &str) -> Option<(ConnectionProfile, Option<String>, Option<String>)> {
        let guard = self.inner.lock().unwrap();
        let p = guard.state.profiles.iter().find(|p| p.id == id && !p.deleted)?.clone();
        let sec = guard.state.secrets.get(id);
        let pwd = sec
            .and_then(|s| s.password_dpapi.as_deref())
            .and_then(|b| dpapi::unprotect_secret(b).ok())
            .map(|z| z.to_string());
        let pass = sec
            .and_then(|s| s.passphrase_dpapi.as_deref())
            .and_then(|b| dpapi::unprotect_secret(b).ok())
            .map(|z| z.to_string());
        Some((p, pwd, pass))
    }

    pub fn save_profile(&self, draft: ProfileDraft) -> Result<ConnectionProfile, String> {
        let mut guard = self.inner.lock().unwrap();
        let mut p = draft.profile;
        if p.id.is_empty() {
            p.id = Uuid::new_v4().to_string();
        }
        p.updated_at = Utc::now();
        p.deleted = false;
        p.deleted_at = None;
        p.purged = false;

        if let Some(pos) = guard.state.profiles.iter().position(|x| x.id == p.id) {
            guard.state.profiles[pos] = p.clone();
        } else {
            guard.state.profiles.push(p.clone());
        }

        let entry = guard.state.secrets.entry(p.id.clone()).or_default();
        if let Some(pwd) = draft.password {
            if !pwd.is_empty() {
                entry.password_dpapi = Some(dpapi::protect_secret(&pwd)?);
            }
        }
        if let Some(pass) = draft.passphrase {
            if !pass.is_empty() {
                entry.passphrase_dpapi = Some(dpapi::protect_secret(&pass)?);
            }
        }

        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)?;
        Ok(p)
    }

    pub fn mark_connected(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        if let Some(p) = guard.state.profiles.iter_mut().find(|p| p.id == id && !p.deleted) {
            p.last_connected = Some(Utc::now());
            p.updated_at = Utc::now();
            self.save_locked(&guard)?;
        }
        Ok(())
    }

    pub fn delete_profile(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        let now = Utc::now();
        if let Some(p) = guard.state.profiles.iter_mut().find(|p| p.id == id) {
            p.deleted = true;
            p.deleted_at = Some(now);
            p.updated_at = now;
            p.purged = false;
        }
        self.prune_expired_tombstones_locked(&mut guard);
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)
    }

    pub fn restore_profile(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        let now = Utc::now();
        if let Some(p) = guard.state.profiles.iter_mut().find(|p| p.id == id && !p.purged) {
            p.deleted = false;
            p.deleted_at = None;
            p.updated_at = now;
        }
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)
    }

    pub fn purge_profile(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        let now = Utc::now();
        if let Some(p) = guard.state.profiles.iter_mut().find(|p| p.id == id) {
            p.deleted = true;
            p.purged = true;
            p.deleted_at = Some(now);
            p.updated_at = now;
        }
        guard.state.secrets.remove(id);
        self.prune_expired_tombstones_locked(&mut guard);
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)
    }

    pub fn save_imported_profiles(&self, profiles: Vec<ConnectionProfile>) -> Result<Vec<ConnectionProfile>, String> {
        let mut guard = self.inner.lock().unwrap();
        for p in &profiles {
            if !guard.state.profiles.iter().any(|existing| !existing.deleted && existing.host == p.host && existing.username == p.username && existing.port == p.port) {
                guard.state.profiles.push(p.clone());
            }
        }
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)?;
        Ok(profiles)
    }

    pub fn list_keys(&self) -> Vec<StoredKeySummary> {
        let guard = self.inner.lock().unwrap();
        guard
            .state
            .keys
            .iter()
            .filter(|k| !k.deleted && !k.purged)
            .map(key_summary)
            .collect()
    }

    pub fn get_key_blob(&self, id: &str) -> Result<StoredKeyBlob, String> {
        let guard = self.inner.lock().unwrap();
        let rec = guard
            .state
            .keys
            .iter()
            .find(|k| k.id == id && !k.deleted && !k.purged)
            .ok_or_else(|| "Key not found".to_string())?;
        let priv_pem = dpapi::unprotect_secret(&rec.private_pem_dpapi)?.to_string();
        let passphrase = match &rec.passphrase_dpapi {
            Some(b) => Some(dpapi::unprotect_secret(b)?.to_string()),
            None => None,
        };
        Ok(StoredKeyBlob {
            id: rec.id.clone(),
            name: rec.name.clone(),
            key_type: rec.key_type.clone(),
            private_pem: priv_pem,
            public_key: rec.public_key.clone(),
            passphrase,
            updated_at: Utc::now(),
            deleted: false,
            deleted_at: None,
            purged: false,
        })
    }

    pub fn store_key(
        &self,
        name: String,
        key_type: String,
        private_pem: String,
        public_key: String,
        passphrase: Option<String>,
    ) -> Result<StoredKeySummary, String> {
        let warning = detect_weak_key_warning(&public_key, &private_pem);
        let rec = ProtectedKeyRecord {
            id: Uuid::new_v4().to_string(),
            name,
            key_type,
            private_pem_dpapi: dpapi::protect_secret(&private_pem)?,
            public_key,
            passphrase_dpapi: match passphrase {
                Some(p) if !p.is_empty() => Some(dpapi::protect_secret(&p)?),
                _ => None,
            },
            warning,
            updated_at: Utc::now().to_rfc3339(),
            deleted: false,
            deleted_at: None,
            purged: false,
        };
        let summary = key_summary(&rec);
        let mut guard = self.inner.lock().unwrap();
        guard.state.keys.push(rec);
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)?;
        Ok(summary)
    }

    pub fn delete_key(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        let now = Utc::now().to_rfc3339();
        if let Some(k) = guard.state.keys.iter_mut().find(|k| k.id == id) {
            k.deleted = true;
            k.deleted_at = Some(now.clone());
            k.updated_at = now;
            k.purged = false;
        }
        self.prune_expired_tombstones_locked(&mut guard);
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)
    }

    pub fn restore_key(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        let now = Utc::now().to_rfc3339();
        if let Some(k) = guard.state.keys.iter_mut().find(|k| k.id == id && !k.purged) {
            k.deleted = false;
            k.deleted_at = None;
            k.updated_at = now;
        }
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)
    }

    pub fn purge_key(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        let now = Utc::now().to_rfc3339();
        if let Some(k) = guard.state.keys.iter_mut().find(|k| k.id == id) {
            k.deleted = true;
            k.purged = true;
            k.deleted_at = Some(now.clone());
            k.updated_at = now;
            k.private_pem_dpapi.clear();
            k.public_key.clear();
            k.passphrase_dpapi = None;
        }
        self.prune_expired_tombstones_locked(&mut guard);
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)
    }

    pub fn list_recycle_bin(&self) -> Vec<RecycleBinItem> {
        let mut guard = self.inner.lock().unwrap();
        self.prune_expired_tombstones_locked(&mut guard);
        let now = Utc::now();
        let mut out = Vec::new();
        for p in &guard.state.profiles {
            if p.deleted && !p.purged {
                let dt = p.deleted_at.unwrap_or(p.updated_at);
                let elapsed_days = (now - dt).num_days().max(0);
                let (stage, rem) = if elapsed_days <= 30 {
                    ("recycle_bin", (30 - elapsed_days).max(0))
                } else {
                    ("archive", (180 - elapsed_days).max(0))
                };
                out.push(RecycleBinItem {
                    kind: "profile".to_string(),
                    id: p.id.clone(),
                    name: p.name.clone(),
                    detail: format!("{}@{}:{}", p.username, p.host, p.port),
                    deleted_at: dt.to_rfc3339(),
                    days_remaining: rem,
                    stage: stage.to_string(),
                });
            }
        }
        for k in &guard.state.keys {
            if k.deleted && !k.purged {
                let dt = k
                    .deleted_at
                    .as_deref()
                    .or(Some(k.updated_at.as_str()))
                    .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
                    .map(|d| d.with_timezone(&Utc))
                    .unwrap_or(now);
                let elapsed_days = (now - dt).num_days().max(0);
                let (stage, rem) = if elapsed_days <= 30 {
                    ("recycle_bin", (30 - elapsed_days).max(0))
                } else {
                    ("archive", (180 - elapsed_days).max(0))
                };
                out.push(RecycleBinItem {
                    kind: "key".to_string(),
                    id: k.id.clone(),
                    name: k.name.clone(),
                    detail: k.key_type.clone(),
                    deleted_at: dt.to_rfc3339(),
                    days_remaining: rem,
                    stage: stage.to_string(),
                });
            }
        }
        out.sort_by(|a, b| b.deleted_at.cmp(&a.deleted_at));
        out
    }

    pub fn list_known_hosts(&self) -> Vec<KnownHostEntry> {
        self.inner.lock().unwrap().state.known_hosts.clone()
    }

    pub fn known_hosts_store(&self) -> KnownHostsStore {
        let entries = self.list_known_hosts();
        KnownHostsStore::from_entries(entries)
    }

    pub fn save_known_hosts(&self, store: &KnownHostsStore) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.known_hosts = store.entries().to_vec();
        self.save_locked(&guard)
    }

    pub fn remove_known_host(&self, host_key_id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.known_hosts.retain(|e| e.host_key_id != host_key_id);
        self.save_locked(&guard)
    }

    pub fn get_preferences(&self) -> AppPreferences {
        self.inner.lock().unwrap().state.preferences.clone()
    }

    pub fn save_preferences(&self, mut prefs: AppPreferences) -> Result<AppPreferences, String> {
        prefs.custom_env_tags = validate_custom_env_tags(&prefs.custom_env_tags)?;
        let mut guard = self.inner.lock().unwrap();
        let tags_changed = guard.state.preferences.custom_env_tags != prefs.custom_env_tags;
        guard.state.preferences = prefs.clone();
        if tags_changed {
            self.touch_local_change_locked(&mut guard);
        }
        self.save_locked(&guard)?;
        Ok(prefs)
    }

    pub fn add_custom_env_tag(&self, raw_name: &str, raw_color: &str) -> Result<AppPreferences, String> {
        let name = normalize_custom_env_tag(raw_name)?;
        let color = CustomTagColor::parse_strict(raw_color)?;
        let mut guard = self.inner.lock().unwrap();
        let mut tags = guard.state.preferences.custom_env_tags.clone();
        tags.push(CustomEnvTag { name, color });
        guard.state.preferences.custom_env_tags = validate_custom_env_tags(&tags)?;
        self.touch_local_change_locked(&mut guard);
        let out = guard.state.preferences.clone();
        self.save_locked(&guard)?;
        Ok(out)
    }

    /// Removes a custom tag (built-ins rejected), freeing its swatch color and reassigning
    /// any matching non-purged hosts to `"none"` without deleting those hosts.
    pub fn delete_custom_env_tag(&self, raw_name: &str) -> Result<(AppPreferences, usize), String> {
        let name = normalize_custom_env_tag(raw_name)?;
        let mut guard = self.inner.lock().unwrap();
        let before = guard.state.preferences.custom_env_tags.len();
        guard
            .state
            .preferences
            .custom_env_tags
            .retain(|t| !t.name.eq_ignore_ascii_case(&name));
        if guard.state.preferences.custom_env_tags.len() == before {
            return Err("Custom tag not found.".to_string());
        }
        let mut moved = 0usize;
        let now = Utc::now();
        for p in &mut guard.state.profiles {
            if !p.purged && p.env_tag.eq_ignore_ascii_case(&name) {
                p.env_tag = "none".to_string();
                p.updated_at = now;
                moved += 1;
            }
        }
        self.touch_local_change_locked(&mut guard);
        let out = guard.state.preferences.clone();
        self.save_locked(&guard)?;
        Ok((out, moved))
    }

    pub fn get_auth_tokens(&self) -> StoredAuthTokens {
        let guard = self.inner.lock().unwrap();
        let refresh_token = guard
            .state
            .refresh_token_dpapi
            .as_deref()
            .and_then(|b| dpapi::unprotect_secret(b).ok())
            .map(|z| z.to_string());
        let trusted_device_token = guard
            .state
            .trusted_2fa_token_dpapi
            .as_deref()
            .and_then(|b| dpapi::unprotect_secret(b).ok())
            .map(|z| z.to_string());
        StoredAuthTokens {
            refresh_token,
            trusted_device_token,
        }
    }

    pub fn save_auth_tokens(
        &self,
        refresh_token: Option<String>,
        trusted_device_token: Option<String>,
    ) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        if let Some(rt) = refresh_token {
            guard.state.refresh_token_dpapi = if rt.is_empty() {
                None
            } else {
                Some(dpapi::protect_secret(&rt)?)
            };
        }
        if let Some(td) = trusted_device_token {
            guard.state.trusted_2fa_token_dpapi = if td.is_empty() {
                None
            } else {
                Some(dpapi::protect_secret(&td)?)
            };
        }
        self.save_locked(&guard)
    }

    pub fn clear_refresh_token(&self, also_clear_trusted_2fa: bool) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.refresh_token_dpapi = None;
        guard.state.vault_sync_secret_dpapi = None;
        guard.state.sync_meta = SyncMetaState::default();
        if also_clear_trusted_2fa {
            guard.state.trusted_2fa_token_dpapi = None;
        }
        self.save_locked(&guard)
    }

    pub fn get_sync_secret(&self) -> Option<String> {
        let guard = self.inner.lock().unwrap();
        guard
            .state
            .vault_sync_secret_dpapi
            .as_deref()
            .and_then(|b| dpapi::unprotect_secret(b).ok())
            .map(|z| z.to_string())
            .filter(|s| !s.is_empty())
    }

    pub fn set_sync_secret(&self, secret: Option<String>, tz_name: Option<String>) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.vault_sync_secret_dpapi = match secret {
            Some(s) if !s.is_empty() => Some(dpapi::protect_secret(&s)?),
            _ => None,
        };
        if let Some(tz) = tz_name.filter(|s| !s.trim().is_empty()) {
            guard.state.sync_meta.local_saved_tz_name = Some(tz);
        }
        self.save_locked(&guard)
    }

    pub fn get_sync_status(&self) -> Result<DesktopSyncStatus, String> {
        let pt = self.export_decrypted_vault_json()?;
        let guard = self.inner.lock().unwrap();
        let has_sync_secret = guard
            .state
            .vault_sync_secret_dpapi
            .as_deref()
            .and_then(|b| dpapi::unprotect_secret(b).ok())
            .map(|z| !z.is_empty())
            .unwrap_or(false);
        let summary = summarize_vault_json(&pt, None)?;
        Ok(DesktopSyncStatus {
            has_sync_secret,
            meta: guard.state.sync_meta.clone(),
            local_summary: summary,
        })
    }

    pub fn mark_synced(&self, hash: String, cloud_version: i64) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.sync_meta.last_synced_hash = Some(hash);
        guard.state.sync_meta.last_synced_cloud_version = Some(cloud_version);
        guard.state.sync_meta.last_synced_at_utc = Some(Utc::now().to_rfc3339());
        guard.state.sync_meta.local_dirty = false;
        self.save_locked(&guard)
    }

    pub fn export_decrypted_vault_json(&self) -> Result<String, String> {
        let guard = self.inner.lock().unwrap();
        let mut secrets_map: HashMap<String, serde_json::Value> = HashMap::new();
        for (id, sec) in &guard.state.secrets {
            let is_purged = guard.state.profiles.iter().any(|p| &p.id == id && p.purged);
            if is_purged {
                continue;
            }
            let pwd = sec.password_dpapi.as_deref().and_then(|b| dpapi::unprotect_secret(b).ok()).map(|z| z.to_string());
            let pass = sec.passphrase_dpapi.as_deref().and_then(|b| dpapi::unprotect_secret(b).ok()).map(|z| z.to_string());
            secrets_map.insert(id.clone(), serde_json::json!({ "password": pwd, "passphrase": pass }));
        }
        let mut keys_out: Vec<serde_json::Value> = Vec::new();
        for k in &guard.state.keys {
            let pem = if k.purged || k.private_pem_dpapi.is_empty() {
                String::new()
            } else {
                dpapi::unprotect_secret(&k.private_pem_dpapi).map(|z| z.to_string()).unwrap_or_default()
            };
            let pass = if k.purged {
                None
            } else {
                k.passphrase_dpapi.as_deref().and_then(|b| dpapi::unprotect_secret(b).ok()).map(|z| z.to_string())
            };
            keys_out.push(serde_json::json!({
                "id": k.id,
                "name": k.name,
                "keyType": k.key_type,
                "privatePem": pem,
                "publicKey": k.public_key,
                "passphrase": pass,
                "fingerprint": if k.public_key.is_empty() { String::new() } else { fingerprint_openssh_pub(&k.public_key) },
                "warning": k.warning,
                "updatedAt": k.updated_at,
                "deleted": k.deleted,
                "deletedAt": k.deleted_at,
                "purged": k.purged,
            }));
        }
        let saved_utc = guard
            .state
            .sync_meta
            .local_saved_at_utc
            .clone()
            .unwrap_or_else(|| Utc::now().to_rfc3339());
        let saved_offset = guard
            .state
            .sync_meta
            .local_saved_tz_offset_minutes
            .unwrap_or_else(|| chrono::Local::now().offset().local_minus_utc() / 60);
        serde_json::to_string(&serde_json::json!({
            "schemaVersion": 1,
            "exportedAt": Utc::now().to_rfc3339(),
            "savedAtUtc": saved_utc,
            "savedTzOffsetMinutes": saved_offset,
            "savedTzName": guard.state.sync_meta.local_saved_tz_name,
            "profiles": guard.state.profiles,
            "secrets": secrets_map,
            "keys": keys_out,
            "knownHosts": guard.state.known_hosts,
            "preferences": guard.state.preferences,
        }))
        .map_err(|e| e.to_string())
    }

    pub fn replace_with_cloud_vault_json(
        &self,
        raw_json: &str,
        cloud_version: i64,
    ) -> Result<usize, String> {
        let v: serde_json::Value =
            serde_json::from_str(raw_json).map_err(|e| format!("Invalid vault payload: {e}"))?;
        let hash = canonical_vault_hash_from_json(raw_json).map_err(|e| e.to_string())?;
        let mut guard = self.inner.lock().unwrap();
        guard.state.profiles.clear();
        guard.state.secrets.clear();
        guard.state.keys.clear();

        let mut count = 0usize;
        if let Some(arr) = v.get("profiles").and_then(|x| x.as_array()) {
            for item in arr {
                let Ok(p) = serde_json::from_value::<ConnectionProfile>(item.clone()) else {
                    continue;
                };
                if !p.deleted && !p.purged {
                    count += 1;
                }
                guard.state.profiles.push(p);
            }
        }
        if let Some(obj) = v.get("secrets").and_then(|x| x.as_object()) {
            for (id, sec) in obj {
                if guard.state.profiles.iter().any(|p| &p.id == id && p.purged) {
                    continue;
                }
                let entry = guard.state.secrets.entry(id.clone()).or_default();
                if let Some(pwd) = sec.get("password").and_then(|x| x.as_str()).filter(|s| !s.is_empty()) {
                    entry.password_dpapi = Some(dpapi::protect_secret(pwd)?);
                }
                if let Some(pass) = sec.get("passphrase").and_then(|x| x.as_str()).filter(|s| !s.is_empty()) {
                    entry.passphrase_dpapi = Some(dpapi::protect_secret(pass)?);
                }
            }
        }
        if let Some(arr) = v.get("keys").and_then(|x| x.as_array()) {
            for item in arr {
                let Some(id) = item.get("id").and_then(|x| x.as_str()) else {
                    continue;
                };
                let purged = item.get("purged").and_then(|x| x.as_bool()).unwrap_or(false);
                let deleted = item.get("deleted").and_then(|x| x.as_bool()).unwrap_or(false) || purged;
                let pem = item.get("privatePem").and_then(|x| x.as_str()).unwrap_or("");
                if !purged && pem.is_empty() {
                    continue;
                }
                let pass = item.get("passphrase").and_then(|x| x.as_str()).filter(|s| !s.is_empty());
                let rec = ProtectedKeyRecord {
                    id: id.to_string(),
                    name: item.get("name").and_then(|x| x.as_str()).unwrap_or("Imported Key").to_string(),
                    key_type: item.get("keyType").and_then(|x| x.as_str()).unwrap_or("ssh-ed25519").to_string(),
                    private_pem_dpapi: if purged { String::new() } else { dpapi::protect_secret(pem)? },
                    public_key: if purged {
                        String::new()
                    } else {
                        item.get("publicKey").and_then(|x| x.as_str()).unwrap_or("").to_string()
                    },
                    passphrase_dpapi: if purged {
                        None
                    } else {
                        match pass {
                            Some(s) => Some(dpapi::protect_secret(s)?),
                            None => None,
                        }
                    },
                    warning: item.get("warning").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    updated_at: item.get("updatedAt").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    deleted,
                    deleted_at: item.get("deletedAt").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    purged,
                };
                if !rec.deleted && !rec.purged {
                    count += 1;
                }
                guard.state.keys.push(rec);
            }
        }
        if let Some(arr) = v.get("knownHosts").and_then(|x| x.as_array()) {
            for item in arr {
                let Ok(kh) = serde_json::from_value::<KnownHostEntry>(item.clone()) else {
                    continue;
                };
                if let Some(pos) = guard.state.known_hosts.iter().position(|e| e.host_key_id == kh.host_key_id) {
                    if kh.last_seen >= guard.state.known_hosts[pos].last_seen {
                        guard.state.known_hosts[pos] = kh;
                    }
                } else {
                    guard.state.known_hosts.push(kh);
                }
            }
        }
        if let Some(prefs_val) = v.get("preferences") {
            if let Ok(incoming_prefs) = serde_json::from_value::<AppPreferences>(prefs_val.clone()) {
                let merged_tags = merge_custom_env_tags(&[], &incoming_prefs.custom_env_tags);
                guard.state.preferences = AppPreferences {
                    custom_env_tags: merged_tags,
                    ..incoming_prefs
                };
            }
        }
        self.prune_expired_tombstones_locked(&mut guard);
        guard.state.sync_meta.last_synced_hash = Some(hash);
        guard.state.sync_meta.last_synced_cloud_version = Some(cloud_version);
        guard.state.sync_meta.last_synced_at_utc = Some(Utc::now().to_rfc3339());
        guard.state.sync_meta.local_saved_at_utc = v
            .get("savedAtUtc")
            .and_then(|x| x.as_str())
            .map(|s| s.to_string())
            .or_else(|| Some(Utc::now().to_rfc3339()));
        if let Some(off) = v.get("savedTzOffsetMinutes").and_then(|x| x.as_i64()) {
            guard.state.sync_meta.local_saved_tz_offset_minutes = Some(off as i32);
        }
        if let Some(tz) = v.get("savedTzName").and_then(|x| x.as_str()) {
            guard.state.sync_meta.local_saved_tz_name = Some(tz.to_string());
        }
        guard.state.sync_meta.local_dirty = false;
        self.save_locked(&guard)?;
        Ok(count)
    }

    pub fn decrypt_cloud_preview_json(
        &self,
        ciphertext_b64: &str,
        nonce_b64: &str,
        kdf_salt_b64: &str,
        client_wrapped_dek_b64: &str,
        email: &str,
        password: &str,
        server_updated_at: Option<&str>,
    ) -> Result<CloudVaultPreview, String> {
        let pt = decrypt_cloud_payload_raw(
            ciphertext_b64,
            nonce_b64,
            kdf_salt_b64,
            client_wrapped_dek_b64,
            email,
            password,
        )?;
        let summary = summarize_vault_json(&pt, server_updated_at)?;
        Ok(CloudVaultPreview {
            payload_json: pt,
            summary,
        })
    }

    pub fn merge_decrypted_vault_json(&self, raw_json: &str) -> Result<usize, String> {
        let v: serde_json::Value = serde_json::from_str(raw_json).map_err(|e| format!("Invalid vault payload: {e}"))?;
        let mut guard = self.inner.lock().unwrap();
        let mut count = 0usize;

        if let Some(arr) = v.get("profiles").and_then(|x| x.as_array()) {
            for item in arr {
                let Ok(p) = serde_json::from_value::<ConnectionProfile>(item.clone()) else { continue };
                if let Some(pos) = guard.state.profiles.iter().position(|e| e.id == p.id) {
                    if p.updated_at >= guard.state.profiles[pos].updated_at {
                        guard.state.profiles[pos] = p;
                        count += 1;
                    }
                } else {
                    guard.state.profiles.push(p);
                    count += 1;
                }
            }
        }
        if let Some(obj) = v.get("secrets").and_then(|x| x.as_object()) {
            for (id, sec) in obj {
                let entry = guard.state.secrets.entry(id.clone()).or_default();
                if let Some(pwd) = sec.get("password").and_then(|x| x.as_str()).filter(|s| !s.is_empty()) {
                    entry.password_dpapi = Some(dpapi::protect_secret(pwd)?);
                }
                if let Some(pass) = sec.get("passphrase").and_then(|x| x.as_str()).filter(|s| !s.is_empty()) {
                    entry.passphrase_dpapi = Some(dpapi::protect_secret(pass)?);
                }
            }
        }
        if let Some(arr) = v.get("keys").and_then(|x| x.as_array()) {
            for item in arr {
                let Some(id) = item.get("id").and_then(|x| x.as_str()) else { continue };
                let purged = item.get("purged").and_then(|x| x.as_bool()).unwrap_or(false);
                let deleted = item.get("deleted").and_then(|x| x.as_bool()).unwrap_or(false) || purged;
                let pem = item.get("privatePem").and_then(|x| x.as_str()).unwrap_or("");
                if !purged && pem.is_empty() { continue; }
                let pass = item.get("passphrase").and_then(|x| x.as_str()).filter(|s| !s.is_empty());
                let upd = item.get("updatedAt").and_then(|x| x.as_str()).unwrap_or("").to_string();
                let rec = ProtectedKeyRecord {
                    id: id.to_string(),
                    name: item.get("name").and_then(|x| x.as_str()).unwrap_or("Imported Key").to_string(),
                    key_type: item.get("keyType").and_then(|x| x.as_str()).unwrap_or("ssh-ed25519").to_string(),
                    private_pem_dpapi: if purged { String::new() } else { dpapi::protect_secret(pem)? },
                    public_key: if purged { String::new() } else { item.get("publicKey").and_then(|x| x.as_str()).unwrap_or("").to_string() },
                    passphrase_dpapi: if purged {
                        None
                    } else {
                        match pass {
                            Some(s) => Some(dpapi::protect_secret(s)?),
                            None => None,
                        }
                    },
                    warning: item.get("warning").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    updated_at: upd.clone(),
                    deleted,
                    deleted_at: item.get("deletedAt").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    purged,
                };
                if let Some(pos) = guard.state.keys.iter().position(|e| e.id == id) {
                    if upd >= guard.state.keys[pos].updated_at {
                        guard.state.keys[pos] = rec;
                        count += 1;
                    }
                } else {
                    guard.state.keys.push(rec);
                    count += 1;
                }
            }
        }
        if let Some(arr) = v.get("knownHosts").and_then(|x| x.as_array()) {
            for item in arr {
                let Ok(kh) = serde_json::from_value::<KnownHostEntry>(item.clone()) else { continue };
                if let Some(pos) = guard.state.known_hosts.iter().position(|e| e.host_key_id == kh.host_key_id) {
                    if kh.last_seen >= guard.state.known_hosts[pos].last_seen {
                        guard.state.known_hosts[pos] = kh;
                    }
                } else {
                    guard.state.known_hosts.push(kh);
                }
            }
        }
        if let Some(prefs_val) = v.get("preferences") {
            if let Ok(incoming_prefs) = serde_json::from_value::<AppPreferences>(prefs_val.clone()) {
                let merged_tags = merge_custom_env_tags(
                    &guard.state.preferences.custom_env_tags,
                    &incoming_prefs.custom_env_tags,
                );
                guard.state.preferences = AppPreferences {
                    custom_env_tags: merged_tags,
                    ..incoming_prefs
                };
            }
        }
        self.prune_expired_tombstones_locked(&mut guard);
        self.touch_local_change_locked(&mut guard);
        self.save_locked(&guard)?;
        Ok(count)
    }

    pub fn export_backup_envelope_json(&self, password: &str) -> Result<String, String> {
        let mut pt = self.export_decrypted_vault_json()?;
        let env = export_encrypted_backup(pt.as_bytes(), password).map_err(|e| e.to_string())?;
        pt.zeroize();
        serde_json::to_string_pretty(&env).map_err(|e| e.to_string())
    }

    pub fn import_backup_envelope_json(&self, envelope_json: &str, password: &str) -> Result<usize, String> {
        let env: BackupFileEnvelope = serde_json::from_str(envelope_json)
            .map_err(|_| "Not a valid EasySSH (.easyssh) backup file.".to_string())?;
        let pt = import_encrypted_backup(&env, password).map_err(|e| e.to_string())?;
        let s = std::str::from_utf8(&pt).map_err(|_| "Corrupt UTF-8 inside backup".to_string())?;
        self.merge_decrypted_vault_json(s)
    }

    pub fn prepare_cloud_push_json(
        &self,
        email: &str,
        password: &str,
        expected_version: i64,
        recovery_mode: &str,
    ) -> Result<serde_json::Value, String> {
        let mut pt = self.export_decrypted_vault_json()?;
        let params = KdfParams::default();
        let salt = generate_salt();
        let derived = derive_master_keys(email, password, &salt, &params).map_err(|e| e.to_string())?;
        let dek = generate_dek();
        let aad_str = format!("{}:v{}:s1", email.trim().to_ascii_lowercase(), expected_version + 1);
        let wrapped = encrypt_aead(&derived.kek, &*dek, aad_str.as_bytes()).map_err(|e| e.to_string())?;
        let enc_vault = encrypt_aead(&dek, pt.as_bytes(), aad_str.as_bytes()).map_err(|e| e.to_string())?;
        pt.zeroize();
        let meta = serde_json::json!({
            "kdfParams": params,
            "wrappedDek": wrapped,
            "aad": aad_str,
        });
        let easy_dek = if recovery_mode == "easy_recovery" {
            Some(B64.encode(&*dek))
        } else {
            None
        };
        Ok(serde_json::json!({
            "expectedVersion": expected_version,
            "ciphertextB64": enc_vault.ciphertext_b64,
            "nonceB64": enc_vault.nonce_b64,
            "kdfSaltB64": B64.encode(salt),
            "clientWrappedDekB64": B64.encode(meta.to_string().as_bytes()),
            "dekForEasyRecoveryB64": easy_dek,
        }))
    }

    pub fn apply_cloud_pull_json(
        &self,
        ciphertext_b64: &str,
        nonce_b64: &str,
        kdf_salt_b64: &str,
        client_wrapped_dek_b64: &str,
        email: &str,
        password: &str,
    ) -> Result<usize, String> {
        let s = decrypt_cloud_payload_raw(
            ciphertext_b64,
            nonce_b64,
            kdf_salt_b64,
            client_wrapped_dek_b64,
            email,
            password,
        )?;
        self.merge_decrypted_vault_json(&s)
    }
}

fn decrypt_cloud_payload_raw(
    ciphertext_b64: &str,
    nonce_b64: &str,
    kdf_salt_b64: &str,
    client_wrapped_dek_b64: &str,
    email: &str,
    password: &str,
) -> Result<String, String> {
    let salt = B64.decode(kdf_salt_b64).map_err(|_| "Invalid vault salt".to_string())?;
    let meta_raw = B64
        .decode(client_wrapped_dek_b64)
        .map_err(|_| "Invalid vault metadata".to_string())?;
    let meta: serde_json::Value =
        serde_json::from_slice(&meta_raw).map_err(|_| "Corrupt vault metadata".to_string())?;
    let params: KdfParams =
        serde_json::from_value(meta["kdfParams"].clone()).map_err(|_| "Invalid KDF params".to_string())?;
    let wrapped: CipherBlob =
        serde_json::from_value(meta["wrappedDek"].clone()).map_err(|_| "Invalid wrapped DEK".to_string())?;
    let aad = meta["aad"].as_str().ok_or_else(|| "Missing vault AAD".to_string())?;
    let derived = derive_master_keys(email, password, &salt, &params).map_err(|e| e.to_string())?;
    let dek_pt = decrypt_aead(&derived.kek, &wrapped, aad.as_bytes()).map_err(|e| e.to_string())?;
    if dek_pt.len() != 32 {
        return Err("Invalid unwrapped DEK length".to_string());
    }
    let mut dek = [0u8; 32];
    dek.copy_from_slice(&dek_pt);
    let blob = CipherBlob {
        nonce_b64: nonce_b64.to_string(),
        ciphertext_b64: ciphertext_b64.to_string(),
    };
    let pt = decrypt_aead(&dek, &blob, aad.as_bytes()).map_err(|e| e.to_string())?;
    dek.zeroize();
    String::from_utf8(pt.to_vec()).map_err(|_| "Corrupt UTF-8 inside cloud vault".to_string())
}

fn summarize_vault_json(raw_json: &str, fallback_utc: Option<&str>) -> Result<VaultSummaryInfo, String> {
    let hash = canonical_vault_hash_from_json(raw_json).map_err(|e| e.to_string())?;
    let v: serde_json::Value =
        serde_json::from_str(raw_json).map_err(|e| format!("Invalid vault JSON: {e}"))?;
    let mut active_hosts = 0usize;
    let mut recycle = 0usize;
    if let Some(arr) = v.get("profiles").and_then(|x| x.as_array()) {
        for p in arr {
            let purged = p.get("purged").and_then(|x| x.as_bool()).unwrap_or(false);
            let deleted = p.get("deleted").and_then(|x| x.as_bool()).unwrap_or(false);
            if !purged && !deleted {
                active_hosts += 1;
            } else if deleted && !purged {
                recycle += 1;
            }
        }
    }
    let mut active_keys = 0usize;
    if let Some(arr) = v.get("keys").and_then(|x| x.as_array()) {
        for k in arr {
            let purged = k.get("purged").and_then(|x| x.as_bool()).unwrap_or(false);
            let deleted = k.get("deleted").and_then(|x| x.as_bool()).unwrap_or(false);
            if !purged && !deleted {
                active_keys += 1;
            } else if deleted && !purged {
                recycle += 1;
            }
        }
    }
    let saved_at_utc = v
        .get("savedAtUtc")
        .and_then(|x| x.as_str())
        .or_else(|| v.get("exportedAt").and_then(|x| x.as_str()))
        .or(fallback_utc)
        .map(|s| s.to_string());
    let saved_tz_offset_minutes = v
        .get("savedTzOffsetMinutes")
        .and_then(|x| x.as_i64())
        .map(|n| n as i32);
    let saved_tz_name = v
        .get("savedTzName")
        .and_then(|x| x.as_str())
        .map(|s| s.to_string());
    Ok(VaultSummaryInfo {
        hash,
        active_hosts,
        active_keys,
        recycle_bin_count: recycle,
        saved_at_utc,
        saved_tz_offset_minutes,
        saved_tz_name,
    })
}

pub fn fingerprint_openssh_pub(pub_line: &str) -> String {
    let parts: Vec<&str> = pub_line.split_whitespace().collect();
    if parts.len() >= 2 {
        if let Ok(raw) = base64::engine::general_purpose::STANDARD.decode(parts[1]) {
            let digest = Sha256::digest(&raw);
            return format!("SHA256:{}", STANDARD_NO_PAD.encode(digest));
        }
    }
    "SHA256:unknown".to_string()
}

fn detect_weak_key_warning(pub_line: &str, pem: &str) -> Option<String> {
    let lower = format!("{pub_line}\n{pem}").to_lowercase();
    if lower.contains("ssh-dss") || lower.contains("dsa private key") {
        return Some("Legacy DSA key detected — migrate to Ed25519.".to_string());
    }
    if lower.contains("ssh-rsa") {
        if let Some(b64) = pub_line.split_whitespace().nth(1) {
            if b64.len() < 360 {
                return Some("Possible weak RSA key (< 2048-bit) — recommend Ed25519.".to_string());
            }
        }
    }
    None
}

fn key_summary(rec: &ProtectedKeyRecord) -> StoredKeySummary {
    StoredKeySummary {
        id: rec.id.clone(),
        name: rec.name.clone(),
        key_type: rec.key_type.clone(),
        public_key: rec.public_key.clone(),
        has_passphrase: rec.passphrase_dpapi.is_some(),
        fingerprint: fingerprint_openssh_pub(&rec.public_key),
        warning: rec.warning.clone(),
        updated_at: rec.updated_at.clone(),
    }
}
