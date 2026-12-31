use aes_gcm::{
    aead::{Aead, KeyInit, Payload},
    Aes256Gcm, Nonce,
};
use argon2::{Algorithm, Argon2, Params, Version};
use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use data_encoding::BASE32_NOPAD;
use hkdf::Hkdf;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use thiserror::Error;
use zeroize::{Zeroize, Zeroizing};

pub const DEFAULT_ARGON2_MEM_KIB: u32 = 65_536; // 64 MiB
pub const DEFAULT_ARGON2_ITERS: u32 = 3;
pub const DEFAULT_ARGON2_PAR: u32 = 4;

const HKDF_INFO_AUTH: &[u8] = b"easyssh/v1/auth-key";
const HKDF_INFO_KEK: &[u8] = b"easyssh/v1/kek";
const HKDF_INFO_RECOVERY: &[u8] = b"easyssh/v1/recovery-kek";

#[derive(Debug, Error)]
pub enum CryptoError {
    #[error("KDF derivation failed")]
    KdfFailed,
    #[error("AEAD encryption failed")]
    EncryptFailed,
    #[error("AEAD decryption failed — wrong key or tampered data")]
    DecryptFailed,
    #[error("Invalid base64 encoding")]
    InvalidBase64,
    #[error("Invalid recovery key format")]
    InvalidRecoveryKey,
    #[error("Invalid nonce or key length")]
    InvalidLength,
    #[error("Serialization error: {0}")]
    Serde(#[from] serde_json::Error),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct KdfParams {
    pub memory_kib: u32,
    pub iterations: u32,
    pub parallelism: u32,
}

impl Default for KdfParams {
    fn default() -> Self {
        Self {
            memory_kib: DEFAULT_ARGON2_MEM_KIB,
            iterations: DEFAULT_ARGON2_ITERS,
            parallelism: DEFAULT_ARGON2_PAR,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CipherBlob {
    pub nonce_b64: String,
    pub ciphertext_b64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupFileEnvelope {
    pub format: String,
    pub schema_version: u32,
    pub kdf_params: KdfParams,
    pub kdf_salt_b64: String,
    pub wrapped_dek: CipherBlob,
    pub vault: CipherBlob,
}

pub struct DerivedKeys {
    pub auth_key: Zeroizing<[u8; 32]>,
    pub kek: Zeroizing<[u8; 32]>,
}

pub fn random_bytes<const N: usize>() -> [u8; N] {
    let mut out = [0u8; N];
    rand::rngs::OsRng.fill_bytes(&mut out);
    out
}

pub fn generate_salt() -> [u8; 16] {
    random_bytes::<16>()
}

pub fn generate_dek() -> Zeroizing<[u8; 32]> {
    Zeroizing::new(random_bytes::<32>())
}

/// Generates a 120-bit Base32 Recovery Key formatted as `XXXX-XXXX-XXXX-XXXX-XXXX-XXXX` (24 chars).
pub fn generate_recovery_key() -> Zeroizing<String> {
    let raw = random_bytes::<15>(); // 120 bits -> exactly 24 Base32 chars
    let encoded = BASE32_NOPAD.encode(&raw);
    let formatted = encoded
        .as_bytes()
        .chunks(4)
        .map(|c| std::str::from_utf8(c).unwrap())
        .collect::<Vec<_>>()
        .join("-");
    Zeroizing::new(formatted)
}

pub fn derive_recovery_kek(recovery_key_formatted: &str) -> Result<Zeroizing<[u8; 32]>, CryptoError> {
    let normalized = recovery_key_formatted
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .collect::<String>()
        .to_ascii_uppercase();
    let raw = BASE32_NOPAD
        .decode(normalized.as_bytes())
        .map_err(|_| CryptoError::InvalidRecoveryKey)?;
    if raw.len() != 15 {
        return Err(CryptoError::InvalidRecoveryKey);
    }
    let hk = Hkdf::<Sha256>::new(Some(b"easyssh-recovery-salt-v1"), &raw);
    let mut out = Zeroizing::new([0u8; 32]);
    hk.expand(HKDF_INFO_RECOVERY, &mut *out)
        .map_err(|_| CryptoError::KdfFailed)?;
    Ok(out)
}

/// Derives split `(authKey, kek)` from normalized email + master password + per-user random salt.
/// The server only ever receives `authKey` (and hashes it again server-side with Argon2id).
pub fn derive_master_keys(
    email: &str,
    password: &str,
    salt: &[u8],
    params: &KdfParams,
) -> Result<DerivedKeys, CryptoError> {
    let norm_email = email.trim().to_ascii_lowercase();
    let mut ikm = Zeroizing::new(Vec::with_capacity(norm_email.len() + 1 + password.len()));
    ikm.extend_from_slice(norm_email.as_bytes());
    ikm.push(b':');
    ikm.extend_from_slice(password.as_bytes());

    let argon_params = Params::new(
        params.memory_kib,
        params.iterations,
        params.parallelism,
        Some(32),
    )
    .map_err(|_| CryptoError::KdfFailed)?;
    let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, argon_params);

    let mut root = Zeroizing::new([0u8; 32]);
    argon2
        .hash_password_into(&ikm, salt, &mut *root)
        .map_err(|_| CryptoError::KdfFailed)?;

    let hk = Hkdf::<Sha256>::new(Some(salt), &*root);
    let mut auth_key = Zeroizing::new([0u8; 32]);
    let mut kek = Zeroizing::new([0u8; 32]);
    hk.expand(HKDF_INFO_AUTH, &mut *auth_key)
        .map_err(|_| CryptoError::KdfFailed)?;
    hk.expand(HKDF_INFO_KEK, &mut *kek)
        .map_err(|_| CryptoError::KdfFailed)?;

    Ok(DerivedKeys { auth_key, kek })
}

pub fn encrypt_aead(key: &[u8; 32], plaintext: &[u8], aad: &[u8]) -> Result<CipherBlob, CryptoError> {
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| CryptoError::InvalidLength)?;
    let nonce_bytes = random_bytes::<12>();
    let nonce = Nonce::from_slice(&nonce_bytes);
    let ct = cipher
        .encrypt(nonce, Payload { msg: plaintext, aad })
        .map_err(|_| CryptoError::EncryptFailed)?;
    Ok(CipherBlob {
        nonce_b64: STANDARD.encode(nonce_bytes),
        ciphertext_b64: STANDARD.encode(ct),
    })
}

pub fn decrypt_aead(key: &[u8; 32], blob: &CipherBlob, aad: &[u8]) -> Result<Zeroizing<Vec<u8>>, CryptoError> {
    let nonce_raw = STANDARD.decode(&blob.nonce_b64).map_err(|_| CryptoError::InvalidBase64)?;
    if nonce_raw.len() != 12 {
        return Err(CryptoError::InvalidLength);
    }
    let ct = STANDARD.decode(&blob.ciphertext_b64).map_err(|_| CryptoError::InvalidBase64)?;
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| CryptoError::InvalidLength)?;
    let nonce = Nonce::from_slice(&nonce_raw);
    let pt = cipher
        .decrypt(nonce, Payload { msg: &ct, aad })
        .map_err(|_| CryptoError::DecryptFailed)?;
    Ok(Zeroizing::new(pt))
}

pub fn wrap_dek(wrapping_key: &[u8; 32], dek: &[u8; 32], aad: &[u8]) -> Result<CipherBlob, CryptoError> {
    encrypt_aead(wrapping_key, dek, aad)
}

pub fn unwrap_dek(wrapping_key: &[u8; 32], wrapped: &CipherBlob, aad: &[u8]) -> Result<Zeroizing<[u8; 32]>, CryptoError> {
    let pt = decrypt_aead(wrapping_key, wrapped, aad)?;
    if pt.len() != 32 {
        return Err(CryptoError::InvalidLength);
    }
    let mut dek = Zeroizing::new([0u8; 32]);
    dek.copy_from_slice(&pt);
    Ok(dek)
}

/// Encrypts a JSON vault payload into a portable `.easyssh` offline backup envelope.
pub fn export_encrypted_backup(plaintext_json: &[u8], password: &str) -> Result<BackupFileEnvelope, CryptoError> {
    let params = KdfParams::default();
    let salt = generate_salt();
    let derived = derive_master_keys("offline-backup", password, &salt, &params)?;
    let dek = generate_dek();
    let aad_dek = b"easyssh-backup-dek-v1";
    let aad_vault = b"easyssh-backup-vault-v1";
    let wrapped_dek = wrap_dek(&derived.kek, &dek, aad_dek)?;
    let vault = encrypt_aead(&dek, plaintext_json, aad_vault)?;
    Ok(BackupFileEnvelope {
        format: "easyssh-backup".to_string(),
        schema_version: 1,
        kdf_params: params,
        kdf_salt_b64: STANDARD.encode(salt),
        wrapped_dek,
        vault,
    })
}

pub fn import_encrypted_backup(env: &BackupFileEnvelope, password: &str) -> Result<Zeroizing<Vec<u8>>, CryptoError> {
    let mut salt = STANDARD.decode(&env.kdf_salt_b64).map_err(|_| CryptoError::InvalidBase64)?;
    let derived = derive_master_keys("offline-backup", password, &salt, &env.kdf_params)?;
    salt.zeroize();
    let dek = unwrap_dek(&derived.kek, &env.wrapped_dek, b"easyssh-backup-dek-v1")?;
    decrypt_aead(&dek, &env.vault, b"easyssh-backup-vault-v1")
}

fn feed_u32(h: &mut Sha256, v: u32) {
    h.update(v.to_be_bytes());
}

fn feed_bool(h: &mut Sha256, b: bool) {
    h.update([if b { 1 } else { 0 }]);
}

fn feed_opt_str(h: &mut Sha256, s: Option<&str>) {
    match s {
        Some(v) => {
            let bytes = v.as_bytes();
            h.update((bytes.len() as u32).to_be_bytes());
            h.update(bytes);
        }
        None => h.update([0xFF, 0xFF, 0xFF, 0xFF]),
    }
}

fn opt_non_empty(v: Option<&serde_json::Value>) -> Option<String> {
    v.and_then(|x| x.as_str())
        .map(|s| s.to_string())
        .filter(|s| !s.is_empty())
}

/// Computes a deterministic SHA-256 hex digest over vault contents (profiles, secrets, keys),
/// ignoring all creation/update/lastConnected/saved timestamps so identical content across
/// Windows, Web, and Android never triggers false conflict prompts.
pub fn canonical_vault_hash_from_json(raw_json: &str) -> Result<String, CryptoError> {
    let root: serde_json::Value = serde_json::from_str(raw_json)?;
    let mut h = Sha256::new();
    h.update(b"EASYSSH-VAULT-CANON-V1\0");

    #[derive(Clone)]
    struct CanonProfile {
        id: String,
        deleted: bool,
        purged: bool,
        name: String,
        host: String,
        port: u32,
        username: String,
        auth_method: String,
        group: String,
        env_tag: String,
        notes: String,
        jump_host_id: Option<String>,
        use_sudo_for_ops: bool,
        key_id: Option<String>,
        private_key_path: String,
        mac_address: Option<String>,
        keep_xrdp_running: bool,
    }

    let mut purged_profile_ids = std::collections::HashSet::new();
    let mut profiles: Vec<CanonProfile> = Vec::new();
    if let Some(arr) = root.get("profiles").and_then(|x| x.as_array()) {
        for p in arr {
            let Some(id) = p.get("id").and_then(|x| x.as_str()).filter(|s| !s.is_empty()) else {
                continue;
            };
            let purged = p.get("purged").and_then(|x| x.as_bool()).unwrap_or(false);
            let deleted = p.get("deleted").and_then(|x| x.as_bool()).unwrap_or(false) || purged;
            if purged {
                purged_profile_ids.insert(id.to_string());
                profiles.push(CanonProfile {
                    id: id.to_string(),
                    deleted: true,
                    purged: true,
                    name: String::new(),
                    host: String::new(),
                    port: 22,
                    username: String::new(),
                    auth_method: "private_key".to_string(),
                    group: String::new(),
                    env_tag: "dev".to_string(),
                    notes: String::new(),
                    jump_host_id: None,
                    use_sudo_for_ops: false,
                    key_id: None,
                    private_key_path: String::new(),
                    mac_address: None,
                    keep_xrdp_running: false,
                });
            } else {
                profiles.push(CanonProfile {
                    id: id.to_string(),
                    deleted,
                    purged: false,
                    name: p.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    host: p.get("host").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    port: p.get("port").and_then(|x| x.as_u64()).unwrap_or(22) as u32,
                    username: p.get("username").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    auth_method: p
                        .get("authMethod")
                        .and_then(|x| x.as_str())
                        .unwrap_or("private_key")
                        .to_string(),
                    group: p.get("group").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    env_tag: p
                        .get("envTag")
                        .and_then(|x| x.as_str())
                        .unwrap_or("dev")
                        .to_ascii_lowercase(),
                    notes: p.get("notes").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    jump_host_id: opt_non_empty(p.get("jumpHostId")),
                    use_sudo_for_ops: p
                        .get("useSudoForOps")
                        .and_then(|x| x.as_bool())
                        .unwrap_or(false),
                    key_id: opt_non_empty(p.get("keyId")),
                    private_key_path: p
                        .get("privateKeyPath")
                        .and_then(|x| x.as_str())
                        .unwrap_or("")
                        .to_string(),
                    mac_address: opt_non_empty(p.get("macAddress")),
                    keep_xrdp_running: p
                        .get("keepXrdpRunning")
                        .and_then(|x| x.as_bool())
                        .unwrap_or(false),
                });
            }
        }
    }
    profiles.sort_by(|a, b| a.id.cmp(&b.id));
    feed_u32(&mut h, profiles.len() as u32);
    for p in &profiles {
        feed_opt_str(&mut h, Some(&p.id));
        feed_bool(&mut h, p.deleted);
        feed_bool(&mut h, p.purged);
        feed_opt_str(&mut h, Some(&p.name));
        feed_opt_str(&mut h, Some(&p.host));
        feed_u32(&mut h, p.port);
        feed_opt_str(&mut h, Some(&p.username));
        feed_opt_str(&mut h, Some(&p.auth_method));
        feed_opt_str(&mut h, Some(&p.group));
        feed_opt_str(&mut h, Some(&p.env_tag));
        feed_opt_str(&mut h, Some(&p.notes));
        feed_opt_str(&mut h, p.jump_host_id.as_deref());
        feed_bool(&mut h, p.use_sudo_for_ops);
        feed_opt_str(&mut h, p.key_id.as_deref());
        feed_opt_str(&mut h, Some(&p.private_key_path));
        feed_opt_str(&mut h, p.mac_address.as_deref());
        feed_bool(&mut h, p.keep_xrdp_running);
    }

    let mut secrets: Vec<(String, Option<String>, Option<String>)> = Vec::new();
    match root.get("secrets") {
        Some(serde_json::Value::Object(map)) => {
            for (pid, val) in map {
                if purged_profile_ids.contains(pid) {
                    continue;
                }
                let pw = opt_non_empty(val.get("password"));
                let pp = opt_non_empty(val.get("passphrase"));
                if pw.is_some() || pp.is_some() {
                    secrets.push((pid.clone(), pw, pp));
                }
            }
        }
        Some(serde_json::Value::Array(arr)) => {
            for val in arr {
                let Some(pid) = val.get("profileId").and_then(|x| x.as_str()).filter(|s| !s.is_empty()) else {
                    continue;
                };
                if purged_profile_ids.contains(pid) {
                    continue;
                }
                let pw = opt_non_empty(val.get("password"));
                let pp = opt_non_empty(val.get("passphrase"));
                if pw.is_some() || pp.is_some() {
                    secrets.push((pid.to_string(), pw, pp));
                }
            }
        }
        _ => {}
    }
    secrets.sort_by(|a, b| a.0.cmp(&b.0));
    feed_u32(&mut h, secrets.len() as u32);
    for (pid, pw, pp) in &secrets {
        feed_opt_str(&mut h, Some(pid));
        feed_opt_str(&mut h, pw.as_deref());
        feed_opt_str(&mut h, pp.as_deref());
    }

    #[derive(Clone)]
    struct CanonKey {
        id: String,
        deleted: bool,
        purged: bool,
        name: String,
        key_type: String,
        private_pem: String,
        public_key: String,
        passphrase: Option<String>,
    }
    let mut keys: Vec<CanonKey> = Vec::new();
    if let Some(arr) = root.get("keys").and_then(|x| x.as_array()) {
        for k in arr {
            let Some(id) = k.get("id").and_then(|x| x.as_str()).filter(|s| !s.is_empty()) else {
                continue;
            };
            let purged = k.get("purged").and_then(|x| x.as_bool()).unwrap_or(false);
            let deleted = k.get("deleted").and_then(|x| x.as_bool()).unwrap_or(false) || purged;
            if purged {
                keys.push(CanonKey {
                    id: id.to_string(),
                    deleted: true,
                    purged: true,
                    name: String::new(),
                    key_type: String::new(),
                    private_pem: String::new(),
                    public_key: String::new(),
                    passphrase: None,
                });
            } else {
                keys.push(CanonKey {
                    id: id.to_string(),
                    deleted,
                    purged: false,
                    name: k.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    key_type: k.get("keyType").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    private_pem: k.get("privatePem").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    public_key: k.get("publicKey").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    passphrase: opt_non_empty(k.get("passphrase")),
                });
            }
        }
    }
    keys.sort_by(|a, b| a.id.cmp(&b.id));
    feed_u32(&mut h, keys.len() as u32);
    for k in &keys {
        feed_opt_str(&mut h, Some(&k.id));
        feed_bool(&mut h, k.deleted);
        feed_bool(&mut h, k.purged);
        feed_opt_str(&mut h, Some(&k.name));
        feed_opt_str(&mut h, Some(&k.key_type));
        feed_opt_str(&mut h, Some(&k.private_pem));
        feed_opt_str(&mut h, Some(&k.public_key));
        feed_opt_str(&mut h, k.passphrase.as_deref());
    }

    // Append customEnvTags only when non-empty so existing v1.1.x vaults preserve identical hashes.
    let mut custom_tags: Vec<(String, String)> = Vec::new();
    if let Some(arr) = root
        .get("preferences")
        .and_then(|p| p.get("customEnvTags"))
        .and_then(|x| x.as_array())
    {
        for t in arr {
            let Some(name) = t
                .get("name")
                .and_then(|x| x.as_str())
                .map(|s| s.split_whitespace().collect::<Vec<_>>().join(" ").to_ascii_lowercase())
                .filter(|s| !s.is_empty())
            else {
                continue;
            };
            let color = t
                .get("color")
                .and_then(|x| x.as_str())
                .unwrap_or("violet")
                .trim()
                .to_ascii_lowercase();
            custom_tags.push((name, color));
        }
    }
    custom_tags.sort_by(|a, b| a.0.cmp(&b.0));
    custom_tags.dedup_by(|a, b| a.0 == b.0);
    if !custom_tags.is_empty() {
        h.update(b"EASYSSH-CUSTOM-TAGS-V1\0");
        feed_u32(&mut h, custom_tags.len() as u32);
        for (name, color) in &custom_tags {
            feed_opt_str(&mut h, Some(name));
            feed_opt_str(&mut h, Some(color));
        }
    }

    let digest = h.finalize();
    Ok(digest.iter().map(|b| format!("{b:02x}")).collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_dual_mode_recovery_and_tamper_rejection() {
        let fast = KdfParams { memory_kib: 8192, iterations: 1, parallelism: 1 };
        let salt = generate_salt();
        let keys = derive_master_keys("Pranav@Example.com", "correct-horse-battery", &salt, &fast).unwrap();
        let dek = generate_dek();
        let aad = b"u_123:v1:s1";

        let wrapped_pw = wrap_dek(&keys.kek, &dek, aad).unwrap();
        let recovery_key = generate_recovery_key();
        assert_eq!(recovery_key.len(), 29); // 24 chars + 5 hyphens
        let rec_kek = derive_recovery_kek(&recovery_key).unwrap();
        let wrapped_rec = wrap_dek(&rec_kek, &dek, aad).unwrap();

        let payload = br#"{"profiles":[{"name":"prod"}]}"#;
        let enc = encrypt_aead(&dek, payload, aad).unwrap();

        // Password unwrap
        let dek_from_pw = unwrap_dek(&keys.kek, &wrapped_pw, aad).unwrap();
        assert_eq!(&*decrypt_aead(&dek_from_pw, &enc, aad).unwrap(), payload);

        // Recovery key unwrap (lowercase, spaces ignored)
        let rec_kek_2 = derive_recovery_kek(&recovery_key.to_lowercase().replace('-', " ")).unwrap();
        let dek_from_rec = unwrap_dek(&rec_kek_2, &wrapped_rec, aad).unwrap();
        assert_eq!(&*decrypt_aead(&dek_from_rec, &enc, aad).unwrap(), payload);

        // Wrong AAD rejected
        assert!(decrypt_aead(&dek_from_pw, &enc, b"u_123:v2:s1").is_err());

        // Auth key differs from KEK
        assert_ne!(&*keys.auth_key, &*keys.kek);
    }

    #[test]
    fn write_and_verify_cross_platform_test_vector() {
        let params = KdfParams { memory_kib: 8192, iterations: 1, parallelism: 1 };
        let salt: [u8; 16] = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16];
        let email = "vector@easyssh.test";
        let password = "EasySSH-Test-Password-2026!";
        let derived = derive_master_keys(email, password, &salt, &params).unwrap();
        let dek: [u8; 32] = [42u8; 32];
        let aad = b"vector-user:v1:s1";
        let plaintext = br#"{"hello":"cross-platform-easyssh"}"#;
        let wrapped = wrap_dek(&derived.kek, &dek, aad).unwrap();
        let vault = encrypt_aead(&dek, plaintext, aad).unwrap();

        let vec_json = serde_json::json!({
            "email": email,
            "password": password,
            "saltB64": STANDARD.encode(salt),
            "kdfParams": params,
            "expectedAuthKeyB64": STANDARD.encode(*derived.auth_key),
            "expectedKekB64": STANDARD.encode(*derived.kek),
            "aadUtf8": std::str::from_utf8(aad).unwrap(),
            "wrappedDek": wrapped,
            "vault": vault,
            "expectedPlaintextUtf8": std::str::from_utf8(plaintext).unwrap(),
        });

        // Write canonical vector file if missing (keeps deterministic reference for Android tests)
        let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../tests/vault_vectors.json");
        if !path.exists() {
            if let Some(parent) = path.parent() {
                std::fs::create_dir_all(parent).unwrap();
            }
            std::fs::write(&path, serde_json::to_string_pretty(&vec_json).unwrap()).unwrap();
        }
        let saved: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&path).unwrap()).unwrap();
        let saved_salt = STANDARD.decode(saved["saltB64"].as_str().unwrap()).unwrap();
        let saved_params: KdfParams = serde_json::from_value(saved["kdfParams"].clone()).unwrap();
        let rederived = derive_master_keys(
            saved["email"].as_str().unwrap(),
            saved["password"].as_str().unwrap(),
            &saved_salt,
            &saved_params,
        ).unwrap();
        assert_eq!(STANDARD.encode(*rederived.auth_key), saved["expectedAuthKeyB64"].as_str().unwrap());
        assert_eq!(STANDARD.encode(*rederived.kek), saved["expectedKekB64"].as_str().unwrap());
        let saved_wrapped: CipherBlob = serde_json::from_value(saved["wrappedDek"].clone()).unwrap();
        let saved_vault: CipherBlob = serde_json::from_value(saved["vault"].clone()).unwrap();
        let saved_aad = saved["aadUtf8"].as_str().unwrap().as_bytes();
        let udek = unwrap_dek(&rederived.kek, &saved_wrapped, saved_aad).unwrap();
        let pt = decrypt_aead(&udek, &saved_vault, saved_aad).unwrap();
        assert_eq!(std::str::from_utf8(&pt).unwrap(), saved["expectedPlaintextUtf8"].as_str().unwrap());
    }

    #[test]
    fn canonical_vault_hash_ignores_timestamps_and_tracks_content() {
        let a = r#"{
            "schemaVersion": 1,
            "exportedAt": "2026-01-01T00:00:00Z",
            "savedAtUtc": "2026-01-01T00:00:00Z",
            "savedTzOffsetMinutes": 330,
            "profiles": [
                {"id": "p2", "name": "B", "host": "2.2.2.2", "port": 22, "username": "root", "authMethod": "password", "updatedAt": "2026-01-01T00:00:00Z", "lastConnected": "2026-01-02T00:00:00Z"},
                {"id": "p1", "name": "A", "host": "1.1.1.1", "port": 22, "username": "ubuntu", "authMethod": "private_key", "updatedAt": "2026-01-01T00:00:00Z", "deleted": false}
            ],
            "secrets": {"p2": {"password": "pw", "passphrase": ""}},
            "keys": [{"id": "k1", "name": "Main", "keyType": "ssh-ed25519", "privatePem": "PEM", "publicKey": "PUB", "updatedAt": "2026-01-01T00:00:00Z"}]
        }"#;
        let b = r#"{
            "schemaVersion": 1,
            "exportedAt": "2026-12-25T10:15:30Z",
            "savedAtUtc": "2026-12-25T10:15:30Z",
            "savedTzOffsetMinutes": -300,
            "profiles": [
                {"id": "p1", "name": "A", "host": "1.1.1.1", "port": 22, "username": "ubuntu", "authMethod": "private_key", "updatedAt": "2026-12-25T10:15:30Z", "deleted": false},
                {"id": "p2", "name": "B", "host": "2.2.2.2", "port": 22, "username": "root", "authMethod": "password", "updatedAt": "2026-12-25T10:15:30Z", "lastConnected": null}
            ],
            "secrets": {"p2": {"password": "pw"}},
            "keys": [{"id": "k1", "name": "Main", "keyType": "ssh-ed25519", "privatePem": "PEM", "publicKey": "PUB", "updatedAt": "2026-12-25T10:15:30Z"}]
        }"#;
        let ha = canonical_vault_hash_from_json(a).unwrap();
        let hb = canonical_vault_hash_from_json(b).unwrap();
        assert_eq!(ha, hb);
        assert_eq!(ha, "f5ded4539592b505d0188f8f5dd55415cdf01564fb305231e6d317a75ed53b32");

        let c = b.replace("\"host\": \"2.2.2.2\"", "\"host\": \"3.3.3.3\"");
        let hc = canonical_vault_hash_from_json(&c).unwrap();
        assert_ne!(ha, hc);
    }

    #[test]
    fn canonical_vault_hash_tracks_custom_tags_without_breaking_empty() {
        let base = r#"{"profiles":[],"secrets":{},"keys":[]}"#;
        let with_empty = r#"{"profiles":[],"secrets":{},"keys":[],"preferences":{"customEnvTags":[]}}"#;
        assert_eq!(
            canonical_vault_hash_from_json(base).unwrap(),
            canonical_vault_hash_from_json(with_empty).unwrap()
        );
        let with_tag = r#"{"profiles":[],"secrets":{},"keys":[],"preferences":{"customEnvTags":[{"name":"LAB","color":"violet"}]}}"#;
        let with_recolor = r#"{"profiles":[],"secrets":{},"keys":[],"preferences":{"customEnvTags":[{"name":"lab","color":"cyan"}]}}"#;
        assert_ne!(
            canonical_vault_hash_from_json(base).unwrap(),
            canonical_vault_hash_from_json(with_tag).unwrap()
        );
        assert_ne!(
            canonical_vault_hash_from_json(with_tag).unwrap(),
            canonical_vault_hash_from_json(with_recolor).unwrap()
        );
    }
}
