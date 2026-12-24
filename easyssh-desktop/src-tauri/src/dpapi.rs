use base64::{engine::general_purpose::STANDARD as B64, Engine};
use zeroize::Zeroizing;

/// Encrypts a secret UTF-8 string using Windows DPAPI (`CryptProtectData`),
/// scoped to the current Windows user with `CRYPTPROTECT_UI_FORBIDDEN`.
/// Returns Base64-encoded ciphertext. Empty input returns empty string.
#[cfg(windows)]
pub fn protect_secret(plaintext: &str) -> Result<String, String> {
    if plaintext.is_empty() {
        return Ok(String::new());
    }
    use std::ptr;
    use windows_sys::Win32::Security::Cryptography::{
        CryptProtectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };
    use windows_sys::Win32::Foundation::LocalFree;

    let bytes = Zeroizing::new(plaintext.as_bytes().to_vec());
    let in_blob = CRYPT_INTEGER_BLOB {
        cbData: u32::try_from(bytes.len()).map_err(|_| "Secret too large".to_string())?,
        pbData: bytes.as_ptr() as *mut u8,
    };
    let mut out_blob = CRYPT_INTEGER_BLOB {
        cbData: 0,
        pbData: ptr::null_mut(),
    };
    let ok = unsafe {
        CryptProtectData(
            &in_blob,
            ptr::null(),
            ptr::null(),
            ptr::null(),
            ptr::null(),
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut out_blob,
        )
    };
    if ok == 0 {
        return Err("DPAPI CryptProtectData failed".to_string());
    }
    let slice = unsafe { std::slice::from_raw_parts(out_blob.pbData, out_blob.cbData as usize) };
    let encoded = B64.encode(slice);
    unsafe {
        LocalFree(out_blob.pbData as _);
    }
    Ok(encoded)
}

#[cfg(windows)]
pub fn unprotect_secret(encoded: &str) -> Result<Zeroizing<String>, String> {
    if encoded.is_empty() {
        return Ok(Zeroizing::new(String::new()));
    }
    use std::ptr;
    use windows_sys::Win32::Security::Cryptography::{
        CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };
    use windows_sys::Win32::Foundation::LocalFree;

    let cipher = B64
        .decode(encoded)
        .map_err(|e| format!("Invalid DPAPI blob: {e}"))?;
    let in_blob = CRYPT_INTEGER_BLOB {
        cbData: u32::try_from(cipher.len()).map_err(|_| "Blob too large".to_string())?,
        pbData: cipher.as_ptr() as *mut u8,
    };
    let mut out_blob = CRYPT_INTEGER_BLOB {
        cbData: 0,
        pbData: ptr::null_mut(),
    };
    let ok = unsafe {
        CryptUnprotectData(
            &in_blob,
            ptr::null_mut(),
            ptr::null(),
            ptr::null(),
            ptr::null(),
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut out_blob,
        )
    };
    if ok == 0 {
        return Err("DPAPI CryptUnprotectData failed".to_string());
    }
    let slice = unsafe { std::slice::from_raw_parts(out_blob.pbData, out_blob.cbData as usize) };
    let raw_vec = Zeroizing::new(slice.to_vec());
    unsafe {
        LocalFree(out_blob.pbData as _);
    }
    let s = String::from_utf8(raw_vec.to_vec()).map_err(|e| format!("Invalid UTF-8: {e}"))?;
    Ok(Zeroizing::new(s))
}

#[cfg(not(windows))]
pub fn protect_secret(plaintext: &str) -> Result<String, String> {
    Ok(B64.encode(plaintext.as_bytes()))
}

#[cfg(not(windows))]
pub fn unprotect_secret(encoded: &str) -> Result<Zeroizing<String>, String> {
    let bytes = B64.decode(encoded).map_err(|e| e.to_string())?;
    String::from_utf8(bytes)
        .map(Zeroizing::new)
        .map_err(|e| e.to_string())
}
