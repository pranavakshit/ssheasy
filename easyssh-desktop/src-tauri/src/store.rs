use crate::dpapi;
use chrono::Utc;
use easyssh_core::known_hosts::KnownHostsStore;
use easyssh_core::models::{AppPreferences, ConnectionProfile, KnownHostEntry, StoredKeyBlob};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use base64::{engine::general_purpose::{STANDARD as B64, STANDARD_NO_PAD}, Engine};
use easyssh_core::crypto::{
    decrypt_aead, derive_master_keys, encrypt_aead, export_encrypted_backup, generate_dek,
    generate_salt, import_encrypted_backup, BackupFileEnvelope, CipherBlob, KdfParams,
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

        self.save_locked(&guard)?;
        Ok(p)
    }

    pub fn mark_connected(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        if let Some(p) = guard.state.profiles.iter_mut().find(|p| p.id == id) {
            p.last_connected = Some(Utc::now());
            p.updated_at = Utc::now();
            self.save_locked(&guard)?;
        }
        Ok(())
    }

    pub fn delete_profile(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.profiles.retain(|p| p.id != id);
        guard.state.secrets.remove(id);
        self.save_locked(&guard)
    }

    pub fn save_imported_profiles(&self, profiles: Vec<ConnectionProfile>) -> Result<Vec<ConnectionProfile>, String> {
        let mut guard = self.inner.lock().unwrap();
        for p in &profiles {
            if !guard.state.profiles.iter().any(|existing| existing.host == p.host && existing.username == p.username && existing.port == p.port) {
                guard.state.profiles.push(p.clone());
            }
        }
        self.save_locked(&guard)?;
        Ok(profiles)
    }

    pub fn list_keys(&self) -> Vec<StoredKeySummary> {
        let guard = self.inner.lock().unwrap();
        guard.state.keys.iter().map(key_summary).collect()
    }

    pub fn get_key_blob(&self, id: &str) -> Result<StoredKeyBlob, String> {
        let guard = self.inner.lock().unwrap();
        let rec = guard
            .state
            .keys
            .iter()
            .find(|k| k.id == id)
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
        };
        let summary = key_summary(&rec);
        let mut guard = self.inner.lock().unwrap();
        guard.state.keys.push(rec);
        self.save_locked(&guard)?;
        Ok(summary)
    }

    pub fn delete_key(&self, id: &str) -> Result<(), String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.keys.retain(|k| k.id != id);
        self.save_locked(&guard)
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

    pub fn save_preferences(&self, prefs: AppPreferences) -> Result<AppPreferences, String> {
        let mut guard = self.inner.lock().unwrap();
        guard.state.preferences = prefs.clone();
        self.save_locked(&guard)?;
        Ok(prefs)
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
        if also_clear_trusted_2fa {
            guard.state.trusted_2fa_token_dpapi = None;
        }
        self.save_locked(&guard)
    }

    pub fn export_decrypted_vault_json(&self) -> Result<String, String> {
        let guard = self.inner.lock().unwrap();
        let mut secrets_map: HashMap<String, serde_json::Value> = HashMap::new();
        for (id, sec) in &guard.state.secrets {
            let pwd = sec.password_dpapi.as_deref().and_then(|b| dpapi::unprotect_secret(b).ok()).map(|z| z.to_string());
            let pass = sec.passphrase_dpapi.as_deref().and_then(|b| dpapi::unprotect_secret(b).ok()).map(|z| z.to_string());
            secrets_map.insert(id.clone(), serde_json::json!({ "password": pwd, "passphrase": pass }));
        }
        let mut keys_out: Vec<serde_json::Value> = Vec::new();
        for k in &guard.state.keys {
            let pem = dpapi::unprotect_secret(&k.private_pem_dpapi).map(|z| z.to_string()).unwrap_or_default();
            let pass = k.passphrase_dpapi.as_deref().and_then(|b| dpapi::unprotect_secret(b).ok()).map(|z| z.to_string());
            keys_out.push(serde_json::json!({
                "id": k.id,
                "name": k.name,
                "keyType": k.key_type,
                "privatePem": pem,
                "publicKey": k.public_key,
                "passphrase": pass,
                "fingerprint": fingerprint_openssh_pub(&k.public_key),
                "warning": k.warning,
                "updatedAt": k.updated_at,
                "deleted": false,
            }));
        }
        serde_json::to_string(&serde_json::json!({
            "schemaVersion": 1,
            "exportedAt": Utc::now().to_rfc3339(),
            "profiles": guard.state.profiles,
            "secrets": secrets_map,
            "keys": keys_out,
            "knownHosts": guard.state.known_hosts,
            "preferences": guard.state.preferences,
        }))
        .map_err(|e| e.to_string())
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
                let pem = item.get("privatePem").and_then(|x| x.as_str()).unwrap_or("");
                if pem.is_empty() { continue; }
                let pass = item.get("passphrase").and_then(|x| x.as_str()).filter(|s| !s.is_empty());
                let upd = item.get("updatedAt").and_then(|x| x.as_str()).unwrap_or("").to_string();
                let rec = ProtectedKeyRecord {
                    id: id.to_string(),
                    name: item.get("name").and_then(|x| x.as_str()).unwrap_or("Imported Key").to_string(),
                    key_type: item.get("keyType").and_then(|x| x.as_str()).unwrap_or("ssh-ed25519").to_string(),
                    private_pem_dpapi: dpapi::protect_secret(pem)?,
                    public_key: item.get("publicKey").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    passphrase_dpapi: match pass {
                        Some(s) => Some(dpapi::protect_secret(s)?),
                        None => None,
                    },
                    warning: item.get("warning").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    updated_at: upd.clone(),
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
        let salt = B64.decode(kdf_salt_b64).map_err(|_| "Invalid vault salt".to_string())?;
        let meta_raw = B64.decode(client_wrapped_dek_b64).map_err(|_| "Invalid vault metadata".to_string())?;
        let meta: serde_json::Value = serde_json::from_slice(&meta_raw).map_err(|_| "Corrupt vault metadata".to_string())?;
        let params: KdfParams = serde_json::from_value(meta["kdfParams"].clone()).map_err(|_| "Invalid KDF params".to_string())?;
        let wrapped: CipherBlob = serde_json::from_value(meta["wrappedDek"].clone()).map_err(|_| "Invalid wrapped DEK".to_string())?;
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
        let s = std::str::from_utf8(&pt).map_err(|_| "Corrupt UTF-8 inside cloud vault".to_string())?;
        self.merge_decrypted_vault_json(s)
    }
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
