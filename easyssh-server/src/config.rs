use base64::{engine::general_purpose::STANDARD as B64, Engine};
use rand::RngCore;
use std::fs;
use std::path::PathBuf;
use zeroize::Zeroizing;

#[derive(Clone)]
pub struct SmtpConfig {
    pub host: String,
    pub port: u16,
    pub user: String,
    pub pass: Zeroizing<String>,
    pub from: String,
}

#[derive(Clone)]
pub struct AppConfig {
    pub bind_addr: String,
    pub data_dir: PathBuf,
    pub static_dir: PathBuf,
    pub allowed_origin: String,
    pub public_base_url: String,
    pub allow_dev_origin: bool,
    pub cookie_secure: bool,
    pub jwt_secret: Zeroizing<Vec<u8>>,
    pub recovery_kms_key: Zeroizing<[u8; 32]>,
    pub totp_enc_key: Zeroizing<[u8; 32]>,
    pub smtp: Option<SmtpConfig>,
    pub owner_email: Option<String>,
    pub admin_notify_email: Option<String>,
    pub webauthn_rp_id: String,
    pub android_cert_sha256: String,
}

fn decode_32_key(raw: &str, name: &str) -> [u8; 32] {
    let trimmed = raw.trim();
    if let Ok(bytes) = B64.decode(trimmed) {
        if bytes.len() == 32 {
            let mut out = [0u8; 32];
            out.copy_from_slice(&bytes);
            return out;
        }
    }
    if trimmed.len() == 64 && trimmed.chars().all(|c| c.is_ascii_hexdigit()) {
        let mut out = [0u8; 32];
        for i in 0..32 {
            out[i] = u8::from_str_radix(&trimmed[i * 2..i * 2 + 2], 16).expect("hex");
        }
        return out;
    }
    panic!("{name} must be 32 bytes encoded as base64 or 64-char hex");
}

fn random_32() -> [u8; 32] {
    let mut b = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut b);
    b
}

impl AppConfig {
    pub fn from_env() -> Self {
        let bind_addr = std::env::var("EASYSSH_BIND").unwrap_or_else(|_| "127.0.0.1:8088".into());
        let data_dir = PathBuf::from(std::env::var("EASYSSH_DATA_DIR").unwrap_or_else(|_| "./data".into()));
        let static_dir = PathBuf::from(std::env::var("EASYSSH_STATIC_DIR").unwrap_or_else(|_| "./static".into()));
        let allowed_origin = std::env::var("EASYSSH_ORIGIN")
            .unwrap_or_else(|_| "https://easyssh.pranavakshit.in".into());
        let public_base_url = std::env::var("PUBLIC_BASE_URL")
            .unwrap_or_else(|_| allowed_origin.clone());
        let allow_dev_origin = std::env::var("ALLOW_DEV_ORIGIN").ok().as_deref() == Some("1");
        let cookie_secure = std::env::var("COOKIE_SECURE").ok().as_deref() != Some("0");

        let smtp = match (
            std::env::var("SMTP_HOST").ok().filter(|s| !s.trim().is_empty()),
            std::env::var("SMTP_USER").ok().filter(|s| !s.trim().is_empty()),
            std::env::var("SMTP_PASS").ok().filter(|s| !s.is_empty()),
        ) {
            (Some(host), Some(user), Some(pass)) => {
                let port = std::env::var("SMTP_PORT")
                    .ok()
                    .and_then(|s| s.parse::<u16>().ok())
                    .unwrap_or(587);
                let from = std::env::var("SMTP_FROM")
                    .ok()
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| user.clone());
                Some(SmtpConfig {
                    host,
                    port,
                    user,
                    pass: Zeroizing::new(pass),
                    from,
                })
            }
            _ => None,
        };

        let jwt_secret = match std::env::var("JWT_SECRET") {
            Ok(s) if s.trim().len() >= 32 => Zeroizing::new(s.trim().as_bytes().to_vec()),
            Ok(_) => panic!("JWT_SECRET must be at least 32 characters"),
            Err(_) if allow_dev_origin => Zeroizing::new(random_32().to_vec()),
            Err(_) => panic!("JWT_SECRET environment variable is required"),
        };

        let recovery_kms_key = if let Ok(path) = std::env::var("RECOVERY_KMS_KEY_FILE") {
            let raw = fs::read_to_string(&path).expect("failed reading RECOVERY_KMS_KEY_FILE");
            Zeroizing::new(decode_32_key(&raw, "RECOVERY_KMS_KEY_FILE"))
        } else if let Ok(raw) = std::env::var("RECOVERY_KMS_KEY") {
            Zeroizing::new(decode_32_key(&raw, "RECOVERY_KMS_KEY"))
        } else if allow_dev_origin {
            Zeroizing::new(random_32())
        } else {
            panic!("RECOVERY_KMS_KEY_FILE or RECOVERY_KMS_KEY is required");
        };

        let totp_enc_key = match std::env::var("TOTP_ENCRYPTION_KEY") {
            Ok(raw) => Zeroizing::new(decode_32_key(&raw, "TOTP_ENCRYPTION_KEY")),
            Err(_) if allow_dev_origin => Zeroizing::new(random_32()),
            Err(_) => panic!("TOTP_ENCRYPTION_KEY is required"),
        };

        let owner_email = std::env::var("OWNER_EMAIL")
            .ok()
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| s.contains('@'));
        let admin_notify_email = std::env::var("ADMIN_NOTIFY_EMAIL")
            .ok()
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| s.contains('@'))
            .or_else(|| owner_email.clone());
        let webauthn_rp_id = std::env::var("WEBAUTHN_RP_ID")
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "easyssh.pranavakshit.in".to_string());
        let android_cert_sha256 = std::env::var("ANDROID_CERT_SHA256")
            .ok()
            .map(|s| s.trim().to_ascii_uppercase())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| {
                "2C:57:E7:B5:48:4D:1D:AA:F2:43:81:F6:C0:C0:E2:3E:1B:8B:29:59:CA:4E:41:FF:4C:BA:09:29:AD:D1:37:A6"
                    .to_string()
            });

        fs::create_dir_all(&data_dir).expect("failed creating data_dir");

        Self {
            bind_addr,
            data_dir,
            static_dir,
            allowed_origin,
            public_base_url,
            allow_dev_origin,
            cookie_secure,
            jwt_secret,
            recovery_kms_key,
            totp_enc_key,
            smtp,
            owner_email,
            admin_notify_email,
            webauthn_rp_id,
            android_cert_sha256,
        }
    }

    pub fn is_owner_email(&self, email: &str) -> bool {
        self.owner_email
            .as_deref()
            .map(|o| o.eq_ignore_ascii_case(email.trim()))
            .unwrap_or(false)
    }

    pub fn is_origin_allowed(&self, origin: &str) -> bool {
        if origin == self.allowed_origin || origin == "https://api.pranavakshit.in" {
            return true;
        }
        if self.allow_dev_origin
            && (origin == "http://localhost:1420" || origin == "http://127.0.0.1:1420")
        {
            return true;
        }
        false
    }

    pub fn is_cors_origin_allowed(&self, origin: &str) -> bool {
        if self.is_origin_allowed(origin) {
            return true;
        }
        matches!(
            origin,
            "http://tauri.localhost" | "https://tauri.localhost" | "tauri://localhost"
        )
    }
}
