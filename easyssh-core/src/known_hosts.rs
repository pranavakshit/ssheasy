use crate::models::KnownHostEntry;
use base64::engine::general_purpose::STANDARD_NO_PAD;
use base64::Engine;
use chrono::Utc;
use sha2::{Digest, Sha256};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HostKeyStatus {
    Trusted,
    Unknown {
        host_key_id: String,
        key_type: String,
        fingerprint_sha256: String,
    },
    Changed {
        host_key_id: String,
        key_type: String,
        expected_fingerprint: String,
        presented_fingerprint: String,
    },
}

/// Computes OpenSSH-style `SHA256:<base64-no-pad>` fingerprint from raw host public key blob bytes.
pub fn compute_sha256_fingerprint(public_key_blob: &[u8]) -> String {
    let digest = Sha256::digest(public_key_blob);
    format!("SHA256:{}", STANDARD_NO_PAD.encode(digest))
}

pub fn host_key_id(host: &str, port: u16) -> String {
    format!("{}:{}", host.trim().to_ascii_lowercase(), port)
}

#[derive(Debug, Default)]
pub struct KnownHostsStore {
    entries: Vec<KnownHostEntry>,
}

impl KnownHostsStore {
    pub fn from_entries(entries: Vec<KnownHostEntry>) -> Self {
        Self { entries }
    }

    pub fn entries(&self) -> &[KnownHostEntry] {
        &self.entries
    }

    pub fn verify(&mut self, host: &str, port: u16, key_type: &str, fingerprint: &str) -> HostKeyStatus {
        let id = host_key_id(host, port);
        if let Some(entry) = self.entries.iter_mut().find(|e| e.host_key_id == id) {
            if entry.fingerprint_sha256 == fingerprint && entry.key_type == key_type {
                entry.last_seen = Utc::now();
                HostKeyStatus::Trusted
            } else {
                HostKeyStatus::Changed {
                    host_key_id: id,
                    key_type: key_type.to_string(),
                    expected_fingerprint: entry.fingerprint_sha256.clone(),
                    presented_fingerprint: fingerprint.to_string(),
                }
            }
        } else {
            HostKeyStatus::Unknown {
                host_key_id: id,
                key_type: key_type.to_string(),
                fingerprint_sha256: fingerprint.to_string(),
            }
        }
    }

    pub fn trust(&mut self, host: &str, port: u16, key_type: &str, fingerprint: &str) {
        let id = host_key_id(host, port);
        let now = Utc::now();
        if let Some(entry) = self.entries.iter_mut().find(|e| e.host_key_id == id) {
            entry.key_type = key_type.to_string();
            entry.fingerprint_sha256 = fingerprint.to_string();
            entry.last_seen = now;
        } else {
            self.entries.push(KnownHostEntry {
                host_key_id: id,
                key_type: key_type.to_string(),
                fingerprint_sha256: fingerprint.to_string(),
                first_seen: now,
                last_seen: now,
            });
        }
    }

    pub fn remove(&mut self, host: &str, port: u16) -> bool {
        let id = host_key_id(host, port);
        let before = self.entries.len();
        self.entries.retain(|e| e.host_key_id != id);
        self.entries.len() != before
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tofu_lifecycle_detects_changed_key() {
        let mut store = KnownHostsStore::default();
        let fp1 = compute_sha256_fingerprint(b"ssh-ed25519-key-one");
        let fp2 = compute_sha256_fingerprint(b"ssh-ed25519-key-two");

        assert!(matches!(
            store.verify("example.com", 22, "ssh-ed25519", &fp1),
            HostKeyStatus::Unknown { .. }
        ));
        store.trust("example.com", 22, "ssh-ed25519", &fp1);
        assert_eq!(
            store.verify("EXAMPLE.COM", 22, "ssh-ed25519", &fp1),
            HostKeyStatus::Trusted
        );
        assert!(matches!(
            store.verify("example.com", 22, "ssh-ed25519", &fp2),
            HostKeyStatus::Changed { .. }
        ));
        store.trust("example.com", 22, "ssh-ed25519", &fp2);
        assert_eq!(
            store.verify("example.com", 22, "ssh-ed25519", &fp2),
            HostKeyStatus::Trusted
        );
    }
}
