use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension};
use serde::Serialize;
use std::path::Path;
use std::sync::{Arc, Mutex};
use uuid::Uuid;

#[derive(Clone)]
pub struct Db {
    conn: Arc<Mutex<Connection>>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UserRow {
    pub id: String,
    pub email: String,
    pub password_hash: String,
    pub totp_secret_enc: Option<String>,
    pub totp_enabled: bool,
    pub last_totp_step: i64,
    pub recovery_mode: String,
    pub created_at: String,
    pub deletion_requested_at: Option<String>,
    pub deletion_scheduled_at: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultRow {
    pub version: i64,
    pub ciphertext_b64: String,
    pub nonce_b64: String,
    pub kdf_salt_b64: String,
    pub recovery_mode: String,
    pub client_wrapped_dek_b64: String,
    pub server_wrapped_dek_b64: Option<String>,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceRow {
    pub id: String,
    pub device_label: String,
    pub created_at: String,
    pub expires_at: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SnapshotMeta {
    pub version: i64,
    pub created_at: String,
}

impl Db {
    pub fn open(path: &Path) -> Result<Self, String> {
        let conn = Connection::open(path).map_err(|e| format!("SQLite open failed: {e}"))?;
        conn.execute_batch(
            "PRAGMA journal_mode=WAL;
             PRAGMA foreign_keys=ON;
             PRAGMA busy_timeout=5000;
             CREATE TABLE IF NOT EXISTS users (
                 id TEXT PRIMARY KEY,
                 email TEXT NOT NULL UNIQUE,
                 password_hash TEXT NOT NULL,
                 totp_secret_enc TEXT,
                 totp_enabled INTEGER NOT NULL DEFAULT 0,
                 last_totp_step INTEGER NOT NULL DEFAULT 0,
                 recovery_mode TEXT NOT NULL DEFAULT 'easy_recovery',
                 created_at TEXT NOT NULL,
                 deletion_requested_at TEXT,
                 deletion_scheduled_at TEXT
             );
             CREATE TABLE IF NOT EXISTS vaults (
                 user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                 version INTEGER NOT NULL DEFAULT 1,
                 ciphertext_b64 TEXT NOT NULL,
                 nonce_b64 TEXT NOT NULL,
                 kdf_salt_b64 TEXT NOT NULL,
                 recovery_mode TEXT NOT NULL DEFAULT 'easy_recovery',
                 client_wrapped_dek_b64 TEXT NOT NULL DEFAULT '',
                 server_wrapped_dek_b64 TEXT,
                 updated_at TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS vault_snapshots (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 version INTEGER NOT NULL,
                 ciphertext_b64 TEXT NOT NULL,
                 nonce_b64 TEXT NOT NULL,
                 kdf_salt_b64 TEXT NOT NULL,
                 created_at TEXT NOT NULL
             );
             CREATE INDEX IF NOT EXISTS idx_snapshots_user ON vault_snapshots(user_id, version DESC);
             CREATE TABLE IF NOT EXISTS refresh_sessions (
                 id TEXT PRIMARY KEY,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 token_hash TEXT NOT NULL UNIQUE,
                 device_label TEXT NOT NULL,
                 created_at TEXT NOT NULL,
                 expires_at TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS backup_codes (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 code_hash TEXT NOT NULL,
                 used INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS login_challenges (
                 id TEXT PRIMARY KEY,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 purpose TEXT NOT NULL,
                 attempts INTEGER NOT NULL DEFAULT 0,
                 expires_at INTEGER NOT NULL
             );
             CREATE TABLE IF NOT EXISTS reset_tokens (
                 id TEXT PRIMARY KEY,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 token_hash TEXT NOT NULL UNIQUE,
                 expires_at INTEGER NOT NULL,
                 used INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS trusted_2fa_devices (
                 id TEXT PRIMARY KEY,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 token_hash TEXT NOT NULL UNIQUE,
                 device_label TEXT NOT NULL,
                 created_at TEXT NOT NULL,
                 expires_at TEXT NOT NULL
             );
             CREATE INDEX IF NOT EXISTS idx_trusted_2fa_user ON trusted_2fa_devices(user_id);",
        )
        .map_err(|e| format!("Schema init failed: {e}"))?;
        for col in ["deletion_requested_at", "deletion_scheduled_at"] {
            let mut stmt = conn
                .prepare("PRAGMA table_info(users)")
                .map_err(|e| format!("Column probe failed: {e}"))?;
            let existing: Vec<String> = stmt
                .query_map([], |r| r.get::<_, String>(1))
                .map_err(|e| format!("Column list failed: {e}"))?
                .filter_map(Result::ok)
                .collect();
            if !existing.iter().any(|c| c == col) {
                conn.execute(&format!("ALTER TABLE users ADD COLUMN {col} TEXT"), [])
                    .map_err(|e| format!("Alter users.{col} failed: {e}"))?;
            }
        }
        Ok(Self {
            conn: Arc::new(Mutex::new(conn)),
        })
    }

    pub fn create_user(&self, email: &str, password_hash: &str, recovery_mode: &str) -> Result<UserRow, String> {
        let id = Uuid::new_v4().to_string();
        let now = Utc::now().to_rfc3339();
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO users (id, email, password_hash, recovery_mode, created_at) VALUES (?1, ?2, ?3, ?4, ?5)",
            params![id, email, password_hash, recovery_mode, now],
        )
        .map_err(|e| {
            if e.to_string().contains("UNIQUE") {
                "Account already exists for this email.".to_string()
            } else {
                e.to_string()
            }
        })?;
        Ok(UserRow {
            id,
            email: email.to_string(),
            password_hash: password_hash.to_string(),
            totp_secret_enc: None,
            totp_enabled: false,
            last_totp_step: 0,
            recovery_mode: recovery_mode.to_string(),
            created_at: now,
            deletion_requested_at: None,
            deletion_scheduled_at: None,
        })
    }

    pub fn get_user_by_email(&self, email: &str) -> Result<Option<UserRow>, String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT id, email, password_hash, totp_secret_enc, totp_enabled, last_totp_step, recovery_mode, created_at, deletion_requested_at, deletion_scheduled_at FROM users WHERE email=?1",
            params![email],
            |r| {
                Ok(UserRow {
                    id: r.get(0)?,
                    email: r.get(1)?,
                    password_hash: r.get(2)?,
                    totp_secret_enc: r.get(3)?,
                    totp_enabled: r.get::<_, i64>(4)? != 0,
                    last_totp_step: r.get(5)?,
                    recovery_mode: r.get(6)?,
                    created_at: r.get(7)?,
                    deletion_requested_at: r.get(8)?,
                    deletion_scheduled_at: r.get(9)?,
                })
            },
        )
        .optional()
        .map_err(|e| e.to_string())
    }

    pub fn get_user_by_id(&self, id: &str) -> Result<Option<UserRow>, String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT id, email, password_hash, totp_secret_enc, totp_enabled, last_totp_step, recovery_mode, created_at, deletion_requested_at, deletion_scheduled_at FROM users WHERE id=?1",
            params![id],
            |r| {
                Ok(UserRow {
                    id: r.get(0)?,
                    email: r.get(1)?,
                    password_hash: r.get(2)?,
                    totp_secret_enc: r.get(3)?,
                    totp_enabled: r.get::<_, i64>(4)? != 0,
                    last_totp_step: r.get(5)?,
                    recovery_mode: r.get(6)?,
                    created_at: r.get(7)?,
                    deletion_requested_at: r.get(8)?,
                    deletion_scheduled_at: r.get(9)?,
                })
            },
        )
        .optional()
        .map_err(|e| e.to_string())
    }

    pub fn create_refresh_session(&self, user_id: &str, token_hash: &str, device_label: &str, ttl_days: i64) -> Result<(), String> {
        let now = Utc::now();
        let exp = (now + chrono::Duration::days(ttl_days)).to_rfc3339();
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO refresh_sessions (id, user_id, token_hash, device_label, created_at, expires_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![Uuid::new_v4().to_string(), user_id, token_hash, device_label, now.to_rfc3339(), exp],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn find_refresh_user(&self, token_hash: &str) -> Result<Option<String>, String> {
        let conn = self.conn.lock().unwrap();
        let row: Option<(String, String)> = conn
            .query_row(
                "SELECT user_id, expires_at FROM refresh_sessions WHERE token_hash=?1",
                params![token_hash],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .map_err(|e| e.to_string())?;
        if let Some((uid, exp)) = row {
            if let Ok(dt) = chrono::DateTime::parse_from_rfc3339(&exp) {
                if dt.with_timezone(&Utc) > Utc::now() {
                    return Ok(Some(uid));
                }
            }
            let _ = conn.execute("DELETE FROM refresh_sessions WHERE token_hash=?1", params![token_hash]);
        }
        Ok(None)
    }

    pub fn delete_refresh_token(&self, token_hash: &str) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM refresh_sessions WHERE token_hash=?1", params![token_hash])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_devices(&self, user_id: &str) -> Result<Vec<DeviceRow>, String> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn
            .prepare("SELECT id, device_label, created_at, expires_at FROM refresh_sessions WHERE user_id=?1 ORDER BY created_at DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![user_id], |r| {
                Ok(DeviceRow {
                    id: r.get(0)?,
                    device_label: r.get(1)?,
                    created_at: r.get(2)?,
                    expires_at: r.get(3)?,
                })
            })
            .map_err(|e| e.to_string())?;
        rows.collect::<Result<Vec<_>, _>>().map_err(|e| e.to_string())
    }

    pub fn set_totp_pending(&self, user_id: &str, secret_enc: &str) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE users SET totp_secret_enc=?1, totp_enabled=0 WHERE id=?2",
            params![secret_enc, user_id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn enable_totp(&self, user_id: &str, step: i64, backup_hashes: &[String]) -> Result<(), String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute(
            "UPDATE users SET totp_enabled=1, last_totp_step=?1 WHERE id=?2",
            params![step, user_id],
        )
        .map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM backup_codes WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())?;
        for h in backup_hashes {
            tx.execute(
                "INSERT INTO backup_codes (user_id, code_hash, used) VALUES (?1, ?2, 0)",
                params![user_id, h],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())
    }

    pub fn disable_totp(&self, user_id: &str) -> Result<(), String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute(
            "UPDATE users SET totp_enabled=0, totp_secret_enc=NULL, last_totp_step=0 WHERE id=?1",
            params![user_id],
        )
        .map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM backup_codes WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM trusted_2fa_devices WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())
    }

    pub fn create_trusted_2fa_device(
        &self,
        user_id: &str,
        token_hash: &str,
        device_label: &str,
        ttl_days: i64,
    ) -> Result<(), String> {
        let now = Utc::now();
        let exp = (now + chrono::Duration::days(ttl_days)).to_rfc3339();
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO trusted_2fa_devices (id, user_id, token_hash, device_label, created_at, expires_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![Uuid::new_v4().to_string(), user_id, token_hash, device_label, now.to_rfc3339(), exp],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn is_trusted_2fa_device(&self, user_id: &str, token_hash: &str) -> Result<bool, String> {
        let conn = self.conn.lock().unwrap();
        let exp: Option<String> = conn
            .query_row(
                "SELECT expires_at FROM trusted_2fa_devices WHERE user_id=?1 AND token_hash=?2",
                params![user_id, token_hash],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| e.to_string())?;
        if let Some(exp_str) = exp {
            if let Ok(dt) = chrono::DateTime::parse_from_rfc3339(&exp_str) {
                if dt.with_timezone(&Utc) > Utc::now() {
                    return Ok(true);
                }
            }
            let _ = conn.execute(
                "DELETE FROM trusted_2fa_devices WHERE token_hash=?1",
                params![token_hash],
            );
        }
        Ok(false)
    }

    pub fn revoke_trusted_2fa_devices(&self, user_id: &str) -> Result<usize, String> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM trusted_2fa_devices WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())
    }

    pub fn update_totp_step(&self, user_id: &str, step: i64) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE users SET last_totp_step=?1 WHERE id=?2",
            params![step, user_id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn consume_backup_code(&self, user_id: &str, code_hash: &str) -> Result<bool, String> {
        let conn = self.conn.lock().unwrap();
        let changed = conn
            .execute(
                "UPDATE backup_codes SET used=1 WHERE user_id=?1 AND code_hash=?2 AND used=0",
                params![user_id, code_hash],
            )
            .map_err(|e| e.to_string())?;
        Ok(changed > 0)
    }

    pub fn create_challenge(&self, user_id: &str, purpose: &str, ttl_secs: i64) -> Result<String, String> {
        let id = Uuid::new_v4().to_string();
        let exp = Utc::now().timestamp() + ttl_secs;
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO login_challenges (id, user_id, purpose, attempts, expires_at) VALUES (?1, ?2, ?3, 0, ?4)",
            params![id, user_id, purpose, exp],
        )
        .map_err(|e| e.to_string())?;
        Ok(id)
    }

    /// Increments attempt counter atomically; returns user_id if challenge valid and < 5 attempts.
    pub fn check_and_bump_challenge(&self, id: &str, purpose: &str) -> Result<Option<String>, String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let row: Option<(String, i64, i64)> = tx
            .query_row(
                "SELECT user_id, attempts, expires_at FROM login_challenges WHERE id=?1 AND purpose=?2",
                params![id, purpose],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()
            .map_err(|e| e.to_string())?;
        let Some((uid, attempts, exp)) = row else {
            return Ok(None);
        };
        if Utc::now().timestamp() > exp || attempts >= 5 {
            tx.execute("DELETE FROM login_challenges WHERE id=?1", params![id])
                .map_err(|e| e.to_string())?;
            tx.commit().map_err(|e| e.to_string())?;
            return Ok(None);
        }
        tx.execute("UPDATE login_challenges SET attempts=attempts+1 WHERE id=?1", params![id])
            .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())?;
        Ok(Some(uid))
    }

    pub fn delete_challenge(&self, id: &str) {
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute("DELETE FROM login_challenges WHERE id=?1", params![id]);
    }

    pub fn create_reset_token(&self, user_id: &str, token_hash: &str, ttl_secs: i64) -> Result<(), String> {
        let exp = Utc::now().timestamp() + ttl_secs;
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO reset_tokens (id, user_id, token_hash, expires_at, used) VALUES (?1, ?2, ?3, ?4, 0)",
            params![Uuid::new_v4().to_string(), user_id, token_hash, exp],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn reset_password_with_token(&self, token_hash: &str, new_password_hash: &str) -> Result<Option<String>, String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let row: Option<(String, i64, i64)> = tx
            .query_row(
                "SELECT user_id, expires_at, used FROM reset_tokens WHERE token_hash=?1",
                params![token_hash],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()
            .map_err(|e| e.to_string())?;
        let Some((uid, exp, used)) = row else { return Ok(None) };
        if used != 0 || Utc::now().timestamp() > exp {
            return Ok(None);
        }
        tx.execute("UPDATE reset_tokens SET used=1 WHERE token_hash=?1", params![token_hash])
            .map_err(|e| e.to_string())?;
        tx.execute("UPDATE users SET password_hash=?1 WHERE id=?2", params![new_password_hash, uid])
            .map_err(|e| e.to_string())?;
        // Invalidate existing refresh tokens and 30-day trusted 2FA devices on password reset
        tx.execute("DELETE FROM refresh_sessions WHERE user_id=?1", params![uid])
            .map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM trusted_2fa_devices WHERE user_id=?1", params![uid])
            .map_err(|e| e.to_string())?;
        // If user is in Zero-Knowledge mode, old cloud vault CANNOT be decrypted by new password — wipe vault atomically
        let mode: String = tx
            .query_row("SELECT recovery_mode FROM users WHERE id=?1", params![uid], |r| r.get(0))
            .map_err(|e| e.to_string())?;
        if mode == "zero_knowledge" {
            tx.execute("DELETE FROM vault_snapshots WHERE user_id=?1", params![uid])
                .map_err(|e| e.to_string())?;
            tx.execute("DELETE FROM vaults WHERE user_id=?1", params![uid])
                .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(Some(mode))
    }

    pub fn get_vault(&self, user_id: &str) -> Result<Option<VaultRow>, String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT version, ciphertext_b64, nonce_b64, kdf_salt_b64, recovery_mode, client_wrapped_dek_b64, server_wrapped_dek_b64, updated_at FROM vaults WHERE user_id=?1",
            params![user_id],
            |r| {
                Ok(VaultRow {
                    version: r.get(0)?,
                    ciphertext_b64: r.get(1)?,
                    nonce_b64: r.get(2)?,
                    kdf_salt_b64: r.get(3)?,
                    recovery_mode: r.get(4)?,
                    client_wrapped_dek_b64: r.get(5)?,
                    server_wrapped_dek_b64: r.get(6)?,
                    updated_at: r.get(7)?,
                })
            },
        )
        .optional()
        .map_err(|e| e.to_string())
    }

    /// Optimistic-concurrency vault write keeping the last 10 encrypted snapshots.
    /// Returns Err("CONFLICT:<current_version>") when expected_version mismatches.
    #[allow(clippy::too_many_arguments)]
    pub fn put_vault(
        &self,
        user_id: &str,
        expected_version: i64,
        ciphertext_b64: &str,
        nonce_b64: &str,
        kdf_salt_b64: &str,
        recovery_mode: &str,
        client_wrapped_dek_b64: &str,
        server_wrapped_dek_b64: Option<&str>,
    ) -> Result<i64, String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let now = Utc::now().to_rfc3339();
        let existing_ver: Option<i64> = tx
            .query_row("SELECT version FROM vaults WHERE user_id=?1", params![user_id], |r| r.get(0))
            .optional()
            .map_err(|e| e.to_string())?;
        let current = existing_ver.unwrap_or(0);
        if expected_version != current {
            return Err(format!("CONFLICT:{current}"));
        }
        let next_ver = current + 1;
        if existing_ver.is_some() {
            tx.execute(
                "UPDATE vaults SET version=?1, ciphertext_b64=?2, nonce_b64=?3, kdf_salt_b64=?4, recovery_mode=?5, client_wrapped_dek_b64=?6, server_wrapped_dek_b64=?7, updated_at=?8 WHERE user_id=?9",
                params![next_ver, ciphertext_b64, nonce_b64, kdf_salt_b64, recovery_mode, client_wrapped_dek_b64, server_wrapped_dek_b64, now, user_id],
            )
            .map_err(|e| e.to_string())?;
        } else {
            tx.execute(
                "INSERT INTO vaults (user_id, version, ciphertext_b64, nonce_b64, kdf_salt_b64, recovery_mode, client_wrapped_dek_b64, server_wrapped_dek_b64, updated_at) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9)",
                params![user_id, next_ver, ciphertext_b64, nonce_b64, kdf_salt_b64, recovery_mode, client_wrapped_dek_b64, server_wrapped_dek_b64, now],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.execute(
            "INSERT INTO vault_snapshots (user_id, version, ciphertext_b64, nonce_b64, kdf_salt_b64, created_at) VALUES (?1,?2,?3,?4,?5,?6)",
            params![user_id, next_ver, ciphertext_b64, nonce_b64, kdf_salt_b64, now],
        )
        .map_err(|e| e.to_string())?;
        // Prune to latest 10 snapshots
        tx.execute(
            "DELETE FROM vault_snapshots WHERE user_id=?1 AND id NOT IN (SELECT id FROM vault_snapshots WHERE user_id=?1 ORDER BY id DESC LIMIT 10)",
            params![user_id],
        )
        .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())?;
        Ok(next_ver)
    }

    pub fn list_snapshots(&self, user_id: &str) -> Result<Vec<SnapshotMeta>, String> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn
            .prepare("SELECT version, created_at FROM vault_snapshots WHERE user_id=?1 ORDER BY id DESC LIMIT 10")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![user_id], |r| {
                Ok(SnapshotMeta {
                    version: r.get(0)?,
                    created_at: r.get(1)?,
                })
            })
            .map_err(|e| e.to_string())?;
        rows.collect::<Result<Vec<_>, _>>().map_err(|e| e.to_string())
    }

    /// Atomically switches recovery mode; switching to `zero_knowledge` unconditionally WIPES `server_wrapped_dek_b64`.
    pub fn switch_recovery_mode(
        &self,
        user_id: &str,
        target_mode: &str,
        server_wrapped_dek: Option<&str>,
        prune_snapshots: bool,
    ) -> Result<(), String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute("UPDATE users SET recovery_mode=?1 WHERE id=?2", params![target_mode, user_id])
            .map_err(|e| e.to_string())?;
        if target_mode == "zero_knowledge" {
            tx.execute(
                "UPDATE vaults SET recovery_mode='zero_knowledge', server_wrapped_dek_b64=NULL WHERE user_id=?1",
                params![user_id],
            )
            .map_err(|e| e.to_string())?;
        } else {
            tx.execute(
                "UPDATE vaults SET recovery_mode='easy_recovery', server_wrapped_dek_b64=?1 WHERE user_id=?2",
                params![server_wrapped_dek, user_id],
            )
            .map_err(|e| e.to_string())?;
        }
        if prune_snapshots {
            tx.execute("DELETE FROM vault_snapshots WHERE user_id=?1", params![user_id])
                .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())
    }

    pub fn delete_vault(&self, user_id: &str) -> Result<(), String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM vault_snapshots WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM vaults WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())
    }

    /// Marks an account for deletion `days` from now and clears existing sessions/2FA trusts.
    pub fn schedule_account_deletion(&self, user_id: &str, days: i64) -> Result<(String, String), String> {
        let now = Utc::now();
        let req_at = now.to_rfc3339();
        let sched_at = (now + chrono::Duration::days(days)).to_rfc3339();
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute(
            "UPDATE users SET deletion_requested_at=?1, deletion_scheduled_at=?2 WHERE id=?3",
            params![req_at, sched_at, user_id],
        )
        .map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM refresh_sessions WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM trusted_2fa_devices WHERE user_id=?1", params![user_id])
            .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())?;
        Ok((req_at, sched_at))
    }

    pub fn cancel_account_deletion(&self, user_id: &str) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE users SET deletion_requested_at=NULL, deletion_scheduled_at=NULL WHERE id=?1",
            params![user_id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn hard_delete_expired_accounts(&self) -> Result<usize, String> {
        let now = Utc::now();
        let pending: Vec<(String, String)> = {
            let conn = self.conn.lock().unwrap();
            let mut stmt = conn
                .prepare("SELECT id, deletion_scheduled_at FROM users WHERE deletion_scheduled_at IS NOT NULL")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))
                .map_err(|e| e.to_string())?;
            rows.filter_map(Result::ok).collect()
        };
        let mut deleted = 0usize;
        for (uid, sched_str) in pending {
            let is_due = chrono::DateTime::parse_from_rfc3339(&sched_str)
                .map(|dt| dt.with_timezone(&Utc) <= now)
                .unwrap_or(false);
            if is_due {
                self.hard_delete_account(&uid)?;
                deleted += 1;
            }
        }
        Ok(deleted)
    }

    /// Transactional GDPR / DPDP hard delete removing every row associated with `user_id`.
    pub fn hard_delete_account(&self, user_id: &str) -> Result<(), String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM vault_snapshots WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM vaults WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM refresh_sessions WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM backup_codes WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM login_challenges WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM reset_tokens WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM trusted_2fa_devices WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM users WHERE id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())
    }
}
