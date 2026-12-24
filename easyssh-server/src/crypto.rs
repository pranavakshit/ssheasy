use aes_gcm::{
    aead::{Aead, KeyInit},
    Aes256Gcm, Nonce,
};
use argon2::{
    password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString},
    Argon2,
};
use base64::{engine::general_purpose::{STANDARD as B64, URL_SAFE_NO_PAD as B64URL}, Engine};
use data_encoding::BASE32_NOPAD;
use hmac::{Hmac, Mac};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha1::Sha1;
use sha2::{Digest, Sha256};

type HmacSha256 = Hmac<Sha256>;
type HmacSha1 = Hmac<Sha1>;

pub fn hash_password(password: &str) -> Result<String, String> {
    let salt = SaltString::generate(&mut rand::rngs::OsRng);
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|h| h.to_string())
        .map_err(|e| format!("Password hash failed: {e}"))
}

pub fn verify_password(password: &str, hash: &str) -> bool {
    let Ok(parsed) = PasswordHash::new(hash) else {
        return false;
    };
    Argon2::default()
        .verify_password(password.as_bytes(), &parsed)
        .is_ok()
}

pub fn sha256_hex(input: &str) -> String {
    let d = Sha256::digest(input.as_bytes());
    let mut s = String::with_capacity(64);
    for b in d {
        use std::fmt::Write;
        let _ = write!(&mut s, "{b:02x}");
    }
    s
}

pub fn random_token_b64() -> String {
    let mut b = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut b);
    B64URL.encode(b)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct JwtClaims {
    pub sub: String,
    pub email: String,
    pub exp: i64,
    pub iat: i64,
}

pub fn sign_jwt(claims: &JwtClaims, secret: &[u8]) -> Result<String, String> {
    let header = B64URL.encode(r#"{"alg":"HS256","typ":"JWT"}"#);
    let payload = B64URL.encode(serde_json::to_vec(claims).map_err(|e| e.to_string())?);
    let signing_input = format!("{header}.{payload}");
    let mut mac = <HmacSha256 as hmac::Mac>::new_from_slice(secret).map_err(|e| e.to_string())?;
    mac.update(signing_input.as_bytes());
    let sig = B64URL.encode(mac.finalize().into_bytes());
    Ok(format!("{signing_input}.{sig}"))
}

pub fn verify_jwt(token: &str, secret: &[u8]) -> Result<JwtClaims, String> {
    let mut parts = token.split('.');
    let (Some(h), Some(p), Some(s), None) = (parts.next(), parts.next(), parts.next(), parts.next()) else {
        return Err("Malformed JWT".into());
    };
    let signing_input = format!("{h}.{p}");
    let sig = B64URL.decode(s).map_err(|_| "Invalid JWT sig b64".to_string())?;
    let mut mac = <HmacSha256 as hmac::Mac>::new_from_slice(secret).map_err(|e| e.to_string())?;
    mac.update(signing_input.as_bytes());
    mac.verify_slice(&sig).map_err(|_| "Invalid JWT signature".to_string())?;
    let payload_bytes = B64URL.decode(p).map_err(|_| "Invalid JWT payload".to_string())?;
    let claims: JwtClaims = serde_json::from_slice(&payload_bytes).map_err(|_| "Invalid JWT claims".to_string())?;
    let now = chrono::Utc::now().timestamp();
    if claims.exp <= now {
        return Err("Token expired".into());
    }
    Ok(claims)
}

pub fn aead_encrypt(key: &[u8; 32], plaintext: &[u8]) -> Result<String, String> {
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|e| e.to_string())?;
    let mut nonce_bytes = [0u8; 12];
    rand::rngs::OsRng.fill_bytes(&mut nonce_bytes);
    let ct = cipher
        .encrypt(Nonce::from_slice(&nonce_bytes), plaintext)
        .map_err(|e| format!("AEAD encrypt failed: {e}"))?;
    let mut packed = Vec::with_capacity(12 + ct.len());
    packed.extend_from_slice(&nonce_bytes);
    packed.extend_from_slice(&ct);
    Ok(B64.encode(packed))
}

pub fn aead_decrypt(key: &[u8; 32], packed_b64: &str) -> Result<Vec<u8>, String> {
    let packed = B64.decode(packed_b64).map_err(|e| e.to_string())?;
    if packed.len() < 13 {
        return Err("Invalid ciphertext envelope".into());
    }
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|e| e.to_string())?;
    cipher
        .decrypt(Nonce::from_slice(&packed[..12]), &packed[12..])
        .map_err(|_| "AEAD decrypt failed".into())
}

// ─── RFC 6238 TOTP (6-digit, 30s step, SHA-1, ±1 skew, replay reject) ────

pub fn generate_totp_secret_b32() -> String {
    let mut b = [0u8; 20];
    rand::rngs::OsRng.fill_bytes(&mut b);
    BASE32_NOPAD.encode(&b)
}

pub fn totp_code(secret_b32: &str, time_step: i64) -> Result<String, String> {
    let key = BASE32_NOPAD
        .decode(secret_b32.trim().to_ascii_uppercase().as_bytes())
        .map_err(|_| "Invalid Base32 TOTP secret".to_string())?;
    let mut mac = <HmacSha1 as hmac::Mac>::new_from_slice(&key).map_err(|e| e.to_string())?;
    mac.update(&(time_step as u64).to_be_bytes());
    let hmac_out = mac.finalize().into_bytes();
    let offset = (hmac_out[19] & 0x0f) as usize;
    let bin = ((hmac_out[offset] as u32 & 0x7f) << 24)
        | ((hmac_out[offset + 1] as u32) << 16)
        | ((hmac_out[offset + 2] as u32) << 8)
        | (hmac_out[offset + 3] as u32);
    Ok(format!("{:06}", bin % 1_000_000))
}

/// Returns `Some(matched_step)` if code matches within ±1 time step AND strictly exceeds `last_used_step` (replay protection).
pub fn verify_totp_code(secret_b32: &str, code: &str, now_unix: i64, last_used_step: i64) -> Option<i64> {
    let cleaned = code.trim().replace(' ', "");
    if cleaned.len() != 6 || !cleaned.chars().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let current_step = now_unix / 30;
    for delta in [-1i64, 0, 1] {
        let step = current_step + delta;
        if step <= last_used_step {
            continue;
        }
        if let Ok(expected) = totp_code(secret_b32, step) {
            if constant_time_eq(expected.as_bytes(), cleaned.as_bytes()) {
                return Some(step);
            }
        }
    }
    None
}

pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn generate_backup_codes(count: usize) -> Vec<String> {
    let mut out = Vec::with_capacity(count);
    let alphabet = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let mut rng = rand::rngs::OsRng;
    for _ in 0..count {
        let mut raw = [0u8; 8];
        rng.fill_bytes(&mut raw);
        let s: String = raw.iter().map(|b| alphabet[(*b as usize) % alphabet.len()] as char).collect();
        out.push(format!("{}-{}", &s[..4], &s[4..]));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn totp_skew_and_replay_rejection() {
        let sec = generate_totp_secret_b32();
        let now = 1_700_000_000i64;
        let step = now / 30;
        let code = totp_code(&sec, step).unwrap();
        assert_eq!(verify_totp_code(&sec, &code, now, 0), Some(step));
        // Replaying the exact same step MUST fail!
        assert_eq!(verify_totp_code(&sec, &code, now, step), None);
        // Next step succeeds
        let next = totp_code(&sec, step + 1).unwrap();
        assert_eq!(verify_totp_code(&sec, &next, now, step), Some(step + 1));
    }

    #[test]
    fn aead_and_jwt_roundtrip() {
        let key = [42u8; 32];
        let enc = aead_encrypt(&key, b"super-secret").unwrap();
        assert_eq!(aead_decrypt(&key, &enc).unwrap(), b"super-secret");
        assert!(aead_decrypt(&[1u8; 32], &enc).is_err());

        let claims = JwtClaims {
            sub: "u1".into(),
            email: "a@b.com".into(),
            iat: chrono::Utc::now().timestamp(),
            exp: chrono::Utc::now().timestamp() + 300,
        };
        let tok = sign_jwt(&claims, b"test-secret-key-at-least-32-bytes-long").unwrap();
        let decoded = verify_jwt(&tok, b"test-secret-key-at-least-32-bytes-long").unwrap();
        assert_eq!(decoded.sub, "u1");
    }
}
