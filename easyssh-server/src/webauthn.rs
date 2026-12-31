use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64U, Engine};
use ciborium::Value;
use ed25519_dalek::{Signature as EdSig, Verifier as EdVerifier, VerifyingKey as EdKey};
use p256::ecdsa::{Signature as P256Sig, VerifyingKey as P256Key};
use p256::EncodedPoint;
use serde::Deserialize;
use sha2::{Digest, Sha256};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ClientDataJson {
    #[serde(rename = "type")]
    kind: String,
    challenge: String,
    origin: String,
}

pub struct ParsedAttestation {
    pub credential_id_b64u: String,
    pub cose_key_b64u: String,
    pub sign_count: u32,
}

fn sha256(bytes: &[u8]) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(bytes);
    let out = h.finalize();
    let mut arr = [0u8; 32];
    arr.copy_from_slice(&out);
    arr
}

fn cbor_map_get<'a>(map: &'a [(Value, Value)], key: i128) -> Option<&'a Value> {
    map.iter().find_map(|(k, v)| match k {
        Value::Integer(i) if i128::from(*i) == key => Some(v),
        _ => None,
    })
}

fn cbor_text_get<'a>(map: &'a [(Value, Value)], key: &str) -> Option<&'a Value> {
    map.iter().find_map(|(k, v)| match k {
        Value::Text(s) if s == key => Some(v),
        _ => None,
    })
}

/// Computes `android:apk-key-hash:<base64url>` from colon-separated SHA-256 hex fingerprint.
pub fn android_apk_origin(sha256_colon_hex: &str) -> Option<String> {
    let hex_clean: String = sha256_colon_hex
        .chars()
        .filter(|c| c.is_ascii_hexdigit())
        .collect();
    if hex_clean.len() != 64 {
        return None;
    }
    let mut bytes = [0u8; 32];
    for i in 0..32 {
        bytes[i] = u8::from_str_radix(&hex_clean[i * 2..i * 2 + 2], 16).ok()?;
    }
    Some(format!("android:apk-key-hash:{}", B64U.encode(bytes)))
}

fn verify_client_data(
    client_data_b64u: &str,
    expected_type: &str,
    expected_challenge_b64u: &str,
    allowed_origins: &[String],
) -> Result<[u8; 32], String> {
    let raw = B64U
        .decode(client_data_b64u.trim())
        .map_err(|_| "Invalid clientDataJSON encoding".to_string())?;
    let parsed: ClientDataJson =
        serde_json::from_slice(&raw).map_err(|_| "Malformed clientDataJSON".to_string())?;
    if parsed.kind != expected_type {
        return Err(format!("Unexpected WebAuthn type: {}", parsed.kind));
    }
    if parsed.challenge != expected_challenge_b64u {
        return Err("WebAuthn challenge mismatch".to_string());
    }
    if !allowed_origins.iter().any(|o| o == &parsed.origin) {
        return Err(format!("Disallowed WebAuthn origin: {}", parsed.origin));
    }
    Ok(sha256(&raw))
}

fn validate_cose_key(cose_bytes: &[u8]) -> Result<(), String> {
    let val: Value =
        ciborium::from_reader(cose_bytes).map_err(|_| "Invalid COSE public key CBOR".to_string())?;
    let Value::Map(map) = val else {
        return Err("COSE key must be a CBOR map".to_string());
    };
    let kty = match cbor_map_get(&map, 1) {
        Some(Value::Integer(i)) => i128::from(*i),
        _ => return Err("Missing COSE kty".to_string()),
    };
    match kty {
        // EC2 (ES256 P-256)
        2 => {
            let alg = cbor_map_get(&map, 3).and_then(|v| match v {
                Value::Integer(i) => Some(i128::from(*i)),
                _ => None,
            });
            let crv = cbor_map_get(&map, -1).and_then(|v| match v {
                Value::Integer(i) => Some(i128::from(*i)),
                _ => None,
            });
            if alg != Some(-7) || crv != Some(1) {
                return Err("Only ES256 (P-256) EC2 keys are supported".to_string());
            }
            let (Some(Value::Bytes(x)), Some(Value::Bytes(y))) =
                (cbor_map_get(&map, -2), cbor_map_get(&map, -3))
            else {
                return Err("Missing EC2 x/y coordinates".to_string());
            };
            if x.len() != 32 || y.len() != 32 {
                return Err("Invalid EC2 coordinate length".to_string());
            }
            let mut xb = [0u8; 32];
            let mut yb = [0u8; 32];
            xb.copy_from_slice(x);
            yb.copy_from_slice(y);
            let pt = EncodedPoint::from_affine_coordinates(&xb.into(), &yb.into(), false);
            P256Key::from_encoded_point(&pt).map_err(|_| "Invalid P-256 point".to_string())?;
            Ok(())
        }
        // OKP (Ed25519)
        1 => {
            let alg = cbor_map_get(&map, 3).and_then(|v| match v {
                Value::Integer(i) => Some(i128::from(*i)),
                _ => None,
            });
            let crv = cbor_map_get(&map, -1).and_then(|v| match v {
                Value::Integer(i) => Some(i128::from(*i)),
                _ => None,
            });
            if alg != Some(-8) || crv != Some(6) {
                return Err("Only EdDSA (Ed25519) OKP keys are supported".to_string());
            }
            let Some(Value::Bytes(x)) = cbor_map_get(&map, -2) else {
                return Err("Missing Ed25519 public key bytes".to_string());
            };
            let arr: [u8; 32] = x
                .as_slice()
                .try_into()
                .map_err(|_| "Invalid Ed25519 key length".to_string())?;
            EdKey::from_bytes(&arr).map_err(|_| "Invalid Ed25519 key".to_string())?;
            Ok(())
        }
        _ => Err("Unsupported COSE key type (use ES256 or Ed25519)".to_string()),
    }
}

pub fn verify_registration(
    client_data_b64u: &str,
    attestation_object_b64u: &str,
    expected_challenge_b64u: &str,
    rp_id: &str,
    allowed_origins: &[String],
) -> Result<ParsedAttestation, String> {
    let _ = verify_client_data(
        client_data_b64u,
        "webauthn.create",
        expected_challenge_b64u,
        allowed_origins,
    )?;
    let att_bytes = B64U
        .decode(attestation_object_b64u.trim())
        .map_err(|_| "Invalid attestationObject encoding".to_string())?;
    let val: Value = ciborium::from_reader(att_bytes.as_slice())
        .map_err(|_| "Invalid attestationObject CBOR".to_string())?;
    let Value::Map(map) = val else {
        return Err("attestationObject must be a CBOR map".to_string());
    };
    let Some(Value::Bytes(auth_data)) = cbor_text_get(&map, "authData") else {
        return Err("Missing authData in attestationObject".to_string());
    };
    if auth_data.len() < 55 {
        return Err("Truncated authData".to_string());
    }
    let expected_rp = sha256(rp_id.as_bytes());
    if auth_data[0..32] != expected_rp {
        return Err("WebAuthn rpIdHash mismatch".to_string());
    }
    let flags = auth_data[32];
    if flags & 0x01 == 0 {
        return Err("User presence flag not set".to_string());
    }
    if flags & 0x40 == 0 {
        return Err("Attested credential data missing".to_string());
    }
    let sign_count = u32::from_be_bytes([auth_data[33], auth_data[34], auth_data[35], auth_data[36]]);
    let cred_len = u16::from_be_bytes([auth_data[53], auth_data[54]]) as usize;
    let cred_end = 55 + cred_len;
    if auth_data.len() <= cred_end {
        return Err("Truncated credentialId in authData".to_string());
    }
    let cred_id = &auth_data[55..cred_end];
    let cose_bytes = &auth_data[cred_end..];
    validate_cose_key(cose_bytes)?;
    Ok(ParsedAttestation {
        credential_id_b64u: B64U.encode(cred_id),
        cose_key_b64u: B64U.encode(cose_bytes),
        sign_count,
    })
}

pub fn verify_assertion(
    client_data_b64u: &str,
    auth_data_b64u: &str,
    signature_b64u: &str,
    stored_cose_key_b64u: &str,
    stored_sign_count: u32,
    expected_challenge_b64u: &str,
    rp_id: &str,
    allowed_origins: &[String],
) -> Result<u32, String> {
    let client_hash = verify_client_data(
        client_data_b64u,
        "webauthn.get",
        expected_challenge_b64u,
        allowed_origins,
    )?;
    let auth_data = B64U
        .decode(auth_data_b64u.trim())
        .map_err(|_| "Invalid authenticatorData encoding".to_string())?;
    if auth_data.len() < 37 {
        return Err("Truncated authenticatorData".to_string());
    }
    let expected_rp = sha256(rp_id.as_bytes());
    if auth_data[0..32] != expected_rp {
        return Err("WebAuthn rpIdHash mismatch".to_string());
    }
    let flags = auth_data[32];
    if flags & 0x01 == 0 {
        return Err("User presence flag not set".to_string());
    }
    let new_count = u32::from_be_bytes([auth_data[33], auth_data[34], auth_data[35], auth_data[36]]);
    if (stored_sign_count > 0 || new_count > 0) && new_count <= stored_sign_count {
        return Err("Passkey sign count regression detected (possible cloned authenticator)".to_string());
    }
    let sig_bytes = B64U
        .decode(signature_b64u.trim())
        .map_err(|_| "Invalid signature encoding".to_string())?;
    let cose_bytes = B64U
        .decode(stored_cose_key_b64u.trim())
        .map_err(|_| "Stored COSE key corrupt".to_string())?;

    let mut signed = Vec::with_capacity(auth_data.len() + 32);
    signed.extend_from_slice(&auth_data);
    signed.extend_from_slice(&client_hash);

    let val: Value =
        ciborium::from_reader(cose_bytes.as_slice()).map_err(|_| "COSE decode error".to_string())?;
    let Value::Map(map) = val else {
        return Err("COSE key must be a map".to_string());
    };
    let kty = match cbor_map_get(&map, 1) {
        Some(Value::Integer(i)) => i128::from(*i),
        _ => return Err("Missing COSE kty".to_string()),
    };
    match kty {
        2 => {
            let (Some(Value::Bytes(x)), Some(Value::Bytes(y))) =
                (cbor_map_get(&map, -2), cbor_map_get(&map, -3))
            else {
                return Err("Missing EC2 x/y".to_string());
            };
            let mut xb = [0u8; 32];
            let mut yb = [0u8; 32];
            xb.copy_from_slice(x);
            yb.copy_from_slice(y);
            let pt = EncodedPoint::from_affine_coordinates(&xb.into(), &yb.into(), false);
            let vk = P256Key::from_encoded_point(&pt).map_err(|_| "Invalid P-256 key".to_string())?;
            let sig = P256Sig::from_der(&sig_bytes).map_err(|_| "Invalid DER ES256 signature".to_string())?;
            vk.verify(&signed, &sig)
                .map_err(|_| "Passkey signature verification failed".to_string())?;
        }
        1 => {
            let Some(Value::Bytes(x)) = cbor_map_get(&map, -2) else {
                return Err("Missing Ed25519 key".to_string());
            };
            let arr: [u8; 32] = x
                .as_slice()
                .try_into()
                .map_err(|_| "Invalid Ed25519 key len".to_string())?;
            let vk = EdKey::from_bytes(&arr).map_err(|_| "Invalid Ed25519 key".to_string())?;
            let sig_arr: [u8; 64] = sig_bytes
                .as_slice()
                .try_into()
                .map_err(|_| "Invalid Ed25519 signature len".to_string())?;
            let sig = EdSig::from_bytes(&sig_arr);
            vk.verify(&signed, &sig)
                .map_err(|_| "Passkey signature verification failed".to_string())?;
        }
        _ => return Err("Unsupported COSE key type".to_string()),
    }
    Ok(new_count)
}
