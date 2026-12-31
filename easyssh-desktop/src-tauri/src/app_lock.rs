use serde::Serialize;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LockCapabilities {
    pub platform: &'static str,
    pub biometrics_available: bool,
    pub native_passkey_available: bool,
    pub label: &'static str,
}

#[cfg(windows)]
pub fn capabilities() -> LockCapabilities {
    let passkey_ok = unsafe {
        let lib = windows_sys::Win32::System::LibraryLoader::LoadLibraryA(b"webauthn.dll\0".as_ptr());
        if !lib.is_null() {
            windows_sys::Win32::Foundation::FreeLibrary(lib);
            true
        } else {
            false
        }
    };
    LockCapabilities {
        platform: "windows",
        biometrics_available: true,
        native_passkey_available: passkey_ok,
        label: "Windows Hello (Biometrics / PIN)",
    }
}

#[cfg(target_os = "linux")]
pub fn capabilities() -> LockCapabilities {
    let has_pkexec = std::process::Command::new("sh")
        .arg("-c")
        .arg("command -v pkexec >/dev/null 2>&1")
        .status()
        .map(|s| s.success())
        .unwrap_or(false);
    let has_fprint = std::process::Command::new("sh")
        .arg("-c")
        .arg("command -v fprintd-list >/dev/null 2>&1")
        .status()
        .map(|s| s.success())
        .unwrap_or(false);
    LockCapabilities {
        platform: "linux",
        biometrics_available: has_pkexec || has_fprint,
        native_passkey_available: true, // system browser WebAuthn / CTAP2 callback
        label: if has_fprint {
            "Fingerprint / OS Password (Polkit)"
        } else {
            "OS Password (Polkit)"
        },
    }
}

#[cfg(not(any(windows, target_os = "linux")))]
pub fn capabilities() -> LockCapabilities {
    LockCapabilities {
        platform: "other",
        biometrics_available: false,
        native_passkey_available: false,
        label: "Account Password",
    }
}

/// Triggers native OS biometric/PIN verification:
/// - Windows: WinRT/CredUI Windows Hello prompt (biometrics if enrolled, PIN fallback).
/// - Linux: Polkit `pkexec` prompt (uses `fprintd` fingerprint PAM if enrolled, OS password fallback).
#[cfg(windows)]
pub fn verify_os_user(reason: &str) -> Result<bool, String> {
    // Use native WinRT UserConsentVerifier via PowerShell Hidden helper without storing or echoing credentials,
    // cleanly invoking Windows Hello biometrics with automatic OS PIN fallback.
    let safe_reason: String = reason
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || " .:-_()".contains(*c))
        .take(80)
        .collect();
    let script = format!(
        "[Windows.Security.Credentials.UI.UserConsentVerifier, Windows.Security.Credentials.UI, ContentType = WindowsRuntime] | Out-Null; \
         $op = [Windows.Security.Credentials.UI.UserConsentVerifier]::RequestVerificationAsync('{safe_reason}'); \
         $asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {{ $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' }} | Select-Object -First 1; \
         $t = $asTask.MakeGenericMethod([Windows.Security.Credentials.UI.UserConsentVerificationResult]).Invoke($null, @($op)); \
         $t.Wait(); Write-Output $t.Result"
    );
    let out = std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", &script])
        .output()
        .map_err(|e| format!("Windows Hello check failed: {e}"))?;
    let txt = String::from_utf8_lossy(&out.stdout).trim().to_string();
    match txt.as_str() {
        "Verified" => Ok(true),
        "Canceled" => Ok(false),
        "DeviceNotPresent" | "NotConfiguredForUser" | "DisabledByPolicy" => {
            Err("Windows Hello is not configured on this device — use Passkey or Account Password.".to_string())
        }
        other => Err(format!("Windows Hello returned: {other}")),
    }
}

#[cfg(target_os = "linux")]
pub fn verify_os_user(reason: &str) -> Result<bool, String> {
    let safe_msg: String = reason
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || " .:-_()".contains(*c))
        .take(80)
        .collect();
    let status = std::process::Command::new("pkexec")
        .args(["--disable-internal-agent", "/bin/true"])
        .env("EASYSSH_LOCK_PROMPT", safe_msg)
        .status()
        .or_else(|_| std::process::Command::new("pkexec").arg("/bin/true").status())
        .map_err(|e| format!("Polkit verification failed: {e}"))?;
    Ok(status.success())
}

#[cfg(not(any(windows, target_os = "linux")))]
pub fn verify_os_user(_reason: &str) -> Result<bool, String> {
    Err("Native OS biometric/PIN prompt is supported on Windows and Linux Desktop.".to_string())
}
