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
    pub last_activity_at: String,
    pub inactivity_delete_days: Option<i64>,
    pub never_delete_approved: bool,
    pub accepted_legal_version: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PasskeyRow {
    pub id: String,
    pub user_id: String,
    pub credential_id: String,
    pub cose_key_b64u: String,
    pub sign_count: u32,
    pub transports: String,
    pub device_label: String,
    pub created_at: String,
    pub last_used_at: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RetentionRequestRow {
    pub id: String,
    pub user_id: String,
    pub user_email: Option<String>,
    pub kind: String,
    pub target_days: Option<i64>,
    pub note: String,
    pub status: String,
    pub created_at: String,
    pub resolved_at: Option<String>,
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
             CREATE INDEX IF NOT EXISTS idx_trusted_2fa_user ON trusted_2fa_devices(user_id);
             CREATE TABLE IF NOT EXISTS passkeys (
                 id TEXT PRIMARY KEY,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 credential_id TEXT NOT NULL UNIQUE,
                 cose_key_b64u TEXT NOT NULL,
                 sign_count INTEGER NOT NULL DEFAULT 0,
                 transports TEXT NOT NULL DEFAULT '',
                 device_label TEXT NOT NULL DEFAULT 'Passkey',
                 created_at TEXT NOT NULL,
                 last_used_at TEXT
             );
             CREATE INDEX IF NOT EXISTS idx_passkeys_user ON passkeys(user_id);
             CREATE TABLE IF NOT EXISTS webauthn_challenges (
                 id TEXT PRIMARY KEY,
                 user_id TEXT,
                 challenge_b64u TEXT NOT NULL,
                 purpose TEXT NOT NULL,
                 expires_at INTEGER NOT NULL
             );
             CREATE TABLE IF NOT EXISTS retention_requests (
                 id TEXT PRIMARY KEY,
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 kind TEXT NOT NULL,
                 target_days INTEGER,
                 note TEXT NOT NULL DEFAULT '',
                 status TEXT NOT NULL DEFAULT 'pending',
                 created_at TEXT NOT NULL,
                 resolved_at TEXT
             );
             CREATE INDEX IF NOT EXISTS idx_ret_req_user_time ON retention_requests(user_id, created_at DESC);
             CREATE TABLE IF NOT EXISTS inactivity_warnings (
                 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                 stage TEXT NOT NULL,
                 sent_at TEXT NOT NULL,
                 PRIMARY KEY (user_id, stage)
             );",
        )
        .map_err(|e| format!("Schema init failed: {e}"))?;
        let existing: Vec<String> = {
            let mut stmt = conn
                .prepare("PRAGMA table_info(users)")
                .map_err(|e| format!("Column probe failed: {e}"))?;
            let x = stmt
                .query_map([], |r| r.get::<_, String>(1))
                .map_err(|e| format!("Column list failed: {e}"))?
                .filter_map(Result::ok)
                .collect();
            x
        };
        for (col, ddl) in [
            ("deletion_requested_at", "TEXT"),
            ("deletion_scheduled_at", "TEXT"),
            ("last_activity_at", "TEXT"),
            ("inactivity_delete_days", "INTEGER DEFAULT 365"),
            ("never_delete_approved", "INTEGER NOT NULL DEFAULT 0"),
            ("accepted_legal_version", "TEXT"),
        ] {
            if !existing.iter().any(|c| c == col) {
                conn.execute(&format!("ALTER TABLE users ADD COLUMN {col} {ddl}"), [])
                    .map_err(|e| format!("Alter users.{col} failed: {e}"))?;
            }
        }
        let _ = conn.execute(
            "UPDATE users SET last_activity_at = created_at WHERE last_activity_at IS NULL OR last_activity_at = ''",
            [],
        );
        Ok(Self {
            conn: Arc::new(Mutex::new(conn)),
        })
    }

    pub fn create_user(&self, email: &str, password_hash: &str, recovery_mode: &str) -> Result<UserRow, String> {
        let id = Uuid::new_v4().to_string();
        let now = Utc::now().to_rfc3339();
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO users (id, email, password_hash, recovery_mode, created_at, last_activity_at, inactivity_delete_days, never_delete_approved) VALUES (?1, ?2, ?3, ?4, ?5, ?5, 365, 0)",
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
            created_at: now.clone(),
            deletion_requested_at: None,
            deletion_scheduled_at: None,
            last_activity_at: now,
            inactivity_delete_days: Some(365),
            never_delete_approved: false,
            accepted_legal_version: None,
        })
    }

    fn map_user_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<UserRow> {
        let created_at: String = r.get(7)?;
        let last_activity_at: String = r
            .get::<_, Option<String>>(10)?
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| created_at.clone());
        Ok(UserRow {
            id: r.get(0)?,
            email: r.get(1)?,
            password_hash: r.get(2)?,
            totp_secret_enc: r.get(3)?,
            totp_enabled: r.get::<_, i64>(4)? != 0,
            last_totp_step: r.get(5)?,
            recovery_mode: r.get(6)?,
            created_at,
            deletion_requested_at: r.get(8)?,
            deletion_scheduled_at: r.get(9)?,
            last_activity_at,
            inactivity_delete_days: r.get(11)?,
            never_delete_approved: r.get::<_, Option<i64>>(12)?.unwrap_or(0) != 0,
            accepted_legal_version: r.get(13)?,
        })
    }

    pub fn get_user_by_email(&self, email: &str) -> Result<Option<UserRow>, String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT id, email, password_hash, totp_secret_enc, totp_enabled, last_totp_step, recovery_mode, created_at, deletion_requested_at, deletion_scheduled_at, last_activity_at, inactivity_delete_days, never_delete_approved, accepted_legal_version FROM users WHERE email=?1",
            params![email],
            Self::map_user_row,
        )
        .optional()
        .map_err(|e| e.to_string())
    }

    pub fn get_user_by_id(&self, id: &str) -> Result<Option<UserRow>, String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT id, email, password_hash, totp_secret_enc, totp_enabled, last_totp_step, recovery_mode, created_at, deletion_requested_at, deletion_scheduled_at, last_activity_at, inactivity_delete_days, never_delete_approved, accepted_legal_version FROM users WHERE id=?1",
            params![id],
            Self::map_user_row,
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

    pub fn touch_user_activity(&self, user_id: &str) {
        let now = Utc::now();
        let conn = self.conn.lock().unwrap();
        let current: Option<String> = conn
            .query_row("SELECT last_activity_at FROM users WHERE id=?1", params![user_id], |r| r.get(0))
            .optional()
            .ok()
            .flatten();
        let should_update = match current.as_deref().and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok()) {
            Some(dt) => (now - dt.with_timezone(&Utc)).num_seconds() >= 3600,
            None => true,
        };
        if should_update {
            let _ = conn.execute(
                "UPDATE users SET last_activity_at=?1 WHERE id=?2",
                params![now.to_rfc3339(), user_id],
            );
            let _ = conn.execute("DELETE FROM inactivity_warnings WHERE user_id=?1", params![user_id]);
        }
    }

    pub fn set_accepted_legal_version(&self, user_id: &str, version: &str) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE users SET accepted_legal_version=?1 WHERE id=?2",
            params![version, user_id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn set_inactivity_delete_days(&self, user_id: &str, days: Option<i64>) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE users SET inactivity_delete_days=?1 WHERE id=?2",
            params![days, user_id],
        )
        .map_err(|e| e.to_string())?;
        let _ = conn.execute("DELETE FROM inactivity_warnings WHERE user_id=?1", params![user_id]);
        Ok(())
    }

    pub fn set_never_delete_approved(&self, user_id: &str, approved: bool, days: Option<i64>) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE users SET never_delete_approved=?1, inactivity_delete_days=?2 WHERE id=?3",
            params![if approved { 1i64 } else { 0i64 }, days, user_id],
        )
        .map_err(|e| e.to_string())?;
        let _ = conn.execute("DELETE FROM inactivity_warnings WHERE user_id=?1", params![user_id]);
        Ok(())
    }

    pub fn count_recent_retention_requests(&self, user_id: &str, window_secs: i64) -> Result<i64, String> {
        let cutoff = (Utc::now() - chrono::Duration::seconds(window_secs)).to_rfc3339();
        let conn = self.conn.lock().unwrap();
        let rows: Vec<String> = {
            let mut stmt = conn
                .prepare("SELECT created_at FROM retention_requests WHERE user_id=?1")
                .map_err(|e| e.to_string())?;
            let x = stmt
                .query_map(params![user_id], |r| r.get::<_, String>(0))
                .map_err(|e| e.to_string())?
                .filter_map(Result::ok)
                .collect();
            x
        };
        let cut_dt = chrono::DateTime::parse_from_rfc3339(&cutoff).ok().map(|d| d.with_timezone(&Utc));
        let count = rows
            .into_iter()
            .filter(|s| {
                chrono::DateTime::parse_from_rfc3339(s)
                    .ok()
                    .map(|d| Some(d.with_timezone(&Utc)) >= cut_dt)
                    .unwrap_or(false)
            })
            .count() as i64;
        Ok(count)
    }

    pub fn create_retention_request(
        &self,
        user_id: &str,
        kind: &str,
        target_days: Option<i64>,
        note: &str,
    ) -> Result<RetentionRequestRow, String> {
        let id = Uuid::new_v4().to_string();
        let now = Utc::now().to_rfc3339();
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO retention_requests (id, user_id, kind, target_days, note, status, created_at) VALUES (?1, ?2, ?3, ?4, ?5, 'pending', ?6)",
            params![id, user_id, kind, target_days, note, now],
        )
        .map_err(|e| e.to_string())?;
        Ok(RetentionRequestRow {
            id,
            user_id: user_id.to_string(),
            user_email: None,
            kind: kind.to_string(),
            target_days,
            note: note.to_string(),
            status: "pending".to_string(),
            created_at: now,
            resolved_at: None,
        })
    }

    pub fn list_retention_requests_for_user(&self, user_id: &str) -> Result<Vec<RetentionRequestRow>, String> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn
            .prepare("SELECT id, user_id, kind, target_days, note, status, created_at, resolved_at FROM retention_requests WHERE user_id=?1 ORDER BY created_at DESC LIMIT 20")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![user_id], |r| {
                Ok(RetentionRequestRow {
                    id: r.get(0)?,
                    user_id: r.get(1)?,
                    user_email: None,
                    kind: r.get(2)?,
                    target_days: r.get(3)?,
                    note: r.get(4)?,
                    status: r.get(5)?,
                    created_at: r.get(6)?,
                    resolved_at: r.get(7)?,
                })
            })
            .map_err(|e| e.to_string())?;
        rows.collect::<Result<Vec<_>, _>>().map_err(|e| e.to_string())
    }

    pub fn list_pending_retention_requests(&self) -> Result<Vec<RetentionRequestRow>, String> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn
            .prepare("SELECT rr.id, rr.user_id, u.email, rr.kind, rr.target_days, rr.note, rr.status, rr.created_at, rr.resolved_at FROM retention_requests rr JOIN users u ON u.id = rr.user_id WHERE rr.status='pending' ORDER BY rr.created_at ASC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(RetentionRequestRow {
                    id: r.get(0)?,
                    user_id: r.get(1)?,
                    user_email: Some(r.get(2)?),
                    kind: r.get(3)?,
                    target_days: r.get(4)?,
                    note: r.get(5)?,
                    status: r.get(6)?,
                    created_at: r.get(7)?,
                    resolved_at: r.get(8)?,
                })
            })
            .map_err(|e| e.to_string())?;
        rows.collect::<Result<Vec<_>, _>>().map_err(|e| e.to_string())
    }

    pub fn resolve_retention_request(&self, request_id: &str, approve: bool) -> Result<RetentionRequestRow, String> {
        let req = {
            let conn = self.conn.lock().unwrap();
            conn.query_row(
                "SELECT id, user_id, kind, target_days, note, status, created_at, resolved_at FROM retention_requests WHERE id=?1",
                params![request_id],
                |r| {
                    Ok(RetentionRequestRow {
                        id: r.get(0)?,
                        user_id: r.get(1)?,
                        user_email: None,
                        kind: r.get(2)?,
                        target_days: r.get(3)?,
                        note: r.get(4)?,
                        status: r.get(5)?,
                        created_at: r.get(6)?,
                        resolved_at: r.get(7)?,
                    })
                },
            )
            .optional()
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "Retention request not found".to_string())?
        };
        let now = Utc::now().to_rfc3339();
        let new_status = if approve { "approved" } else { "rejected" };
        if approve {
            match req.kind.as_str() {
                "never_delete" => self.set_never_delete_approved(&req.user_id, true, None)?,
                "enable_auto_delete" => {
                    let days = req.target_days.unwrap_or(365).clamp(30, 365);
                    self.set_never_delete_approved(&req.user_id, false, Some(days))?;
                }
                "restore" => self.cancel_account_deletion(&req.user_id)?,
                "permanent_wipe" => self.hard_delete_account(&req.user_id)?,
                _ => return Err("Unsupported retention request kind".to_string()),
            }
        }
        if !(approve && req.kind == "permanent_wipe") {
            let conn = self.conn.lock().unwrap();
            conn.execute(
                "UPDATE retention_requests SET status=?1, resolved_at=?2 WHERE id=?3",
                params![new_status, now, request_id],
            )
            .map_err(|e| e.to_string())?;
        }
        Ok(RetentionRequestRow {
            status: new_status.to_string(),
            resolved_at: Some(now),
            ..req
        })
    }

    // ─── Passkeys (WebAuthn) ──────────────────────────────────────────────
    pub fn create_webauthn_challenge(&self, user_id: Option<&str>, challenge_b64u: &str, purpose: &str, ttl_secs: i64) -> Result<String, String> {
        let id = Uuid::new_v4().to_string();
        let exp = Utc::now().timestamp() + ttl_secs;
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute("DELETE FROM webauthn_challenges WHERE expires_at < ?1", params![Utc::now().timestamp()]);
        conn.execute(
            "INSERT INTO webauthn_challenges (id, user_id, challenge_b64u, purpose, expires_at) VALUES (?1, ?2, ?3, ?4, ?5)",
            params![id, user_id, challenge_b64u, purpose, exp],
        )
        .map_err(|e| e.to_string())?;
        Ok(id)
    }

    pub fn consume_webauthn_challenge(&self, challenge_id: &str, expected_purpose: &str) -> Result<Option<(Option<String>, String)>, String> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let row: Option<(Option<String>, String, String, i64)> = tx
            .query_row(
                "SELECT user_id, challenge_b64u, purpose, expires_at FROM webauthn_challenges WHERE id=?1",
                params![challenge_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()
            .map_err(|e| e.to_string())?;
        let _ = tx.execute("DELETE FROM webauthn_challenges WHERE id=?1", params![challenge_id]);
        tx.commit().map_err(|e| e.to_string())?;
        let Some((uid, ch, purp, exp)) = row else {
            return Ok(None);
        };
        if purp != expected_purpose || exp < Utc::now().timestamp() {
            return Ok(None);
        }
        Ok(Some((uid, ch)))
    }

    pub fn create_passkey(
        &self,
        user_id: &str,
        credential_id: &str,
        cose_key_b64u: &str,
        sign_count: u32,
        transports: &str,
        device_label: &str,
    ) -> Result<PasskeyRow, String> {
        let id = Uuid::new_v4().to_string();
        let now = Utc::now().to_rfc3339();
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO passkeys (id, user_id, credential_id, cose_key_b64u, sign_count, transports, device_label, created_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![id, user_id, credential_id, cose_key_b64u, sign_count as i64, transports, device_label, now],
        )
        .map_err(|e| e.to_string())?;
        Ok(PasskeyRow {
            id,
            user_id: user_id.to_string(),
            credential_id: credential_id.to_string(),
            cose_key_b64u: cose_key_b64u.to_string(),
            sign_count,
            transports: transports.to_string(),
            device_label: device_label.to_string(),
            created_at: now,
            last_used_at: None,
        })
    }

    pub fn list_passkeys(&self, user_id: &str) -> Result<Vec<PasskeyRow>, String> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn
            .prepare("SELECT id, user_id, credential_id, cose_key_b64u, sign_count, transports, device_label, created_at, last_used_at FROM passkeys WHERE user_id=?1 ORDER BY created_at DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![user_id], |r| {
                Ok(PasskeyRow {
                    id: r.get(0)?,
                    user_id: r.get(1)?,
                    credential_id: r.get(2)?,
                    cose_key_b64u: r.get(3)?,
                    sign_count: r.get::<_, i64>(4)? as u32,
                    transports: r.get(5)?,
                    device_label: r.get(6)?,
                    created_at: r.get(7)?,
                    last_used_at: r.get(8)?,
                })
            })
            .map_err(|e| e.to_string())?;
        rows.collect::<Result<Vec<_>, _>>().map_err(|e| e.to_string())
    }

    pub fn get_passkey_by_cred_id(&self, credential_id: &str) -> Result<Option<PasskeyRow>, String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT id, user_id, credential_id, cose_key_b64u, sign_count, transports, device_label, created_at, last_used_at FROM passkeys WHERE credential_id=?1",
            params![credential_id],
            |r| {
                Ok(PasskeyRow {
                    id: r.get(0)?,
                    user_id: r.get(1)?,
                    credential_id: r.get(2)?,
                    cose_key_b64u: r.get(3)?,
                    sign_count: r.get::<_, i64>(4)? as u32,
                    transports: r.get(5)?,
                    device_label: r.get(6)?,
                    created_at: r.get(7)?,
                    last_used_at: r.get(8)?,
                })
            },
        )
        .optional()
        .map_err(|e| e.to_string())
    }

    pub fn update_passkey_sign_count(&self, id: &str, new_count: u32) -> Result<(), String> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE passkeys SET sign_count=?1, last_used_at=?2 WHERE id=?3",
            params![new_count as i64, Utc::now().to_rfc3339(), id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn delete_passkey(&self, user_id: &str, passkey_id: &str) -> Result<bool, String> {
        let conn = self.conn.lock().unwrap();
        let n = conn
            .execute("DELETE FROM passkeys WHERE id=?1 AND user_id=?2", params![passkey_id, user_id])
            .map_err(|e| e.to_string())?;
        Ok(n > 0)
    }

    pub fn list_inactivity_warnings_due(&self, owner_email: Option<&str>) -> Result<Vec<(String, String, String, i64)>, String> {
        let now = Utc::now();
        let users: Vec<(String, String, String, i64)> = {
            let conn = self.conn.lock().unwrap();
            let mut stmt = conn
                .prepare("SELECT id, email, COALESCE(last_activity_at, created_at), inactivity_delete_days FROM users WHERE deletion_scheduled_at IS NULL AND never_delete_approved=0 AND inactivity_delete_days IS NOT NULL")
                .map_err(|e| e.to_string())?;
            let x = stmt
                .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)))
                .map_err(|e| e.to_string())?
                .filter_map(Result::ok)
                .collect();
            x
        };
        let mut due = Vec::new();
        for (uid, email, last_s, days) in users {
            if owner_email.map(|o| o.eq_ignore_ascii_case(&email)).unwrap_or(false) {
                continue;
            }
            let Ok(last_dt) = chrono::DateTime::parse_from_rfc3339(&last_s) else {
                continue;
            };
            let elapsed_days = (now - last_dt.with_timezone(&Utc)).num_days();
            let remaining = days - elapsed_days;
            let thresholds: (i64, i64) = match days {
                d if d >= 90 => (30, 7),
                60 => (14, 3),
                _ => (7, 1),
            };
            let stage = if remaining <= thresholds.1 && remaining > 0 {
                Some("warn_final")
            } else if remaining <= thresholds.0 && remaining > thresholds.1 {
                Some("warn_early")
            } else {
                None
            };
            if let Some(st) = stage {
                let conn = self.conn.lock().unwrap();
                let sent: Option<String> = conn
                    .query_row(
                        "SELECT sent_at FROM inactivity_warnings WHERE user_id=?1 AND stage=?2",
                        params![uid, st],
                        |r| r.get(0),
                    )
                    .optional()
                    .ok()
                    .flatten();
                if sent.is_none() {
                    due.push((uid, email, st.to_string(), remaining.max(1)));
                }
            }
        }
        Ok(due)
    }

    pub fn mark_inactivity_warning_sent(&self, user_id: &str, stage: &str) {
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute(
            "INSERT OR REPLACE INTO inactivity_warnings (user_id, stage, sent_at) VALUES (?1, ?2, ?3)",
            params![user_id, stage, Utc::now().to_rfc3339()],
        );
    }

    pub fn hard_delete_expired_accounts(&self, owner_email: Option<&str>) -> Result<usize, String> {
        let now = Utc::now();
        let scheduled: Vec<(String, String)> = {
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
        for (uid, sched_str) in scheduled {
            let is_due = chrono::DateTime::parse_from_rfc3339(&sched_str)
                .map(|dt| dt.with_timezone(&Utc) <= now)
                .unwrap_or(false);
            if is_due {
                self.hard_delete_account(&uid)?;
                deleted += 1;
            }
        }
        // Inactive accounts not scheduled for deletion
        let inactive: Vec<(String, String, String, i64)> = {
            let conn = self.conn.lock().unwrap();
            let mut stmt = conn
                .prepare("SELECT id, email, COALESCE(last_activity_at, created_at), inactivity_delete_days FROM users WHERE deletion_scheduled_at IS NULL AND never_delete_approved=0 AND inactivity_delete_days IS NOT NULL")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, String>(2)?, r.get::<_, i64>(3)?)))
                .map_err(|e| e.to_string())?;
            rows.filter_map(Result::ok).collect()
        };
        for (uid, email, last_s, days) in inactive {
            if owner_email.map(|o| o.eq_ignore_ascii_case(&email)).unwrap_or(false) {
                continue;
            }
            if let Ok(last_dt) = chrono::DateTime::parse_from_rfc3339(&last_s) {
                if now - last_dt.with_timezone(&Utc) >= chrono::Duration::days(days) {
                    self.hard_delete_account(&uid)?;
                    deleted += 1;
                }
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
        tx.execute("DELETE FROM passkeys WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM webauthn_challenges WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM retention_requests WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM inactivity_warnings WHERE user_id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM users WHERE id=?1", params![user_id]).map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())
    }
}
