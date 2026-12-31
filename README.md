# EasySSH

Unified, zero-telemetry, **1:1 feature-parity** SSH & Remote Desktop operations suite (**v2.0.2** Android `versionCode = 6` with bundled native FreeRDP `3.10.3`; **v2.0.1** Windows & Linux `.deb`/`.AppImage`; **v2.0.0** Oracle server) across **Windows 10/11 Desktop**, **Linux / ChromeOS**, **Web PWA**, and **Android (Phone, Tablet, Foldable, Samsung DeX, Desktop Mode, Android TV, ChromeOS & read-only Android Auto)**, backed by a self-hosted Rust server deployed at **`https://api.pranavakshit.in/easyssh`** (with legacy **`https://easyssh.pranavakshit.in`** kept live).

Evolved from [ssheasy.com](https://ssheasy.com) (`https://github.com/pranavakshit/ssheasy`).

## Platforms & Architecture

| Platform | Directory / Endpoint | Stack |
|---|---|---|
| **Shared Core** | `easyssh-core/` | Rust crate: models (`180d` Recycle Bin/Archive tombstones, `CustomTagColor` 8 unique swatches, `NONE` default, `RemoteDesktopPrefs`), `shell_quote`, strict validators, SSRF IP guard, Linux/Docker/Systemd/`~/.ssh/config` parsers, TOFU `known_hosts`, Argon2id + HKDF + AES-256-GCM vault crypto, backwards-compatible canonical vault hash (`EASYSSH-CUSTOM-TAGS-V1\0`) |
| **Shared UI (Desktop + Web)** | `easyssh-ui/` | React 18 + TypeScript + Vite (`__EASYSSH_VERSION__`) + `@xterm/xterm` + `@novnc/novnc` built-in VNC viewer + `EnvTagDropdown` (8 unique swatches, delete-to-`NONE`) + `AppLockScreen` (opt-in) + `LegalUpdateModal` + `QuickSwitcherModal` (`Ctrl+K`) + `ClipboardHistoryDrawer` (RAM-only, kill-switch) + 5m Web auto-logout + idle auto-disconnect (`5m–8h`/`Never`) + `180d` Archive + `System / Light / Dark` |
| **Windows 10/11 & Linux Native App** | `easyssh-desktop/` | Tauri v2 + `russh` (`5s × 2` keepalive) + `russh-sftp` + cross-OS Remote Desktop preflight/repair (`ops.rs`) + loopback 256-bit token-auth `vnc_bridge.rs` + `mstsc.exe` / `xfreerdp3` / `remmina` launchers + `app_lock.rs` (Windows Hello `UserConsentVerifier` + `webauthn.dll` probe; Linux Polkit/`fprintd`) + DPAPI store + `180d` Archive; shipped for Windows `x64`/`arm64` (Installer & Portable) |
| **Web PWA & Sync/Relay Server** | `easyssh-server/` → `https://api.pranavakshit.in/easyssh` | Rust `axum` + pure-Rust WebAuthn (`ciborium` + `p256` + `ed25519-dalek`) + `/.well-known/assetlinks.json` + path-scoped `X-Forwarded-Prefix: /easyssh` cookies + `180d` retention & configurable `30/60/90/180/365d` inactivity expiry + bidirectional approval (`Never delete ↔ Auto-delete`, `5 req / 30 min`) + `retention` CLI + `GET /v1/legal/meta` + `POST /v1/legal/acknowledge` + zero-log `/ws/ssh` relay + SMTPS (`lettre`) |
| **Android Adaptive Universal App** | `android-app/` (`in.pranavakshit.easyssh`, `v2.0.2`, `versionCode=6`) | Kotlin + Jetpack Compose, R8-minified V2-signed APKs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `universal`), **bundled native FreeRDP `3.10.3` + OpenSSL `3.3.1` + cJSON `v1.7.18` + `libeasyssh-freerdp.so` JNI bridge** (`cliprdr`, `disp`, OpenSLES `rdpsnd`/`audin`, `rdpdr` via `SafFolderSyncHelper`, MediaStore screenshots) + pure-Kotlin `RfbClient` (VNC/RFB 3.8), shared `RemoteDesktopChrome` (SAF folder picker select/create, opt-in `RECORD_AUDIO`, PiP, rotate, extra keys, clipboard history + kill-switch), `LegalDocDialog` (hardened `WebView`), `BiometricPrompt` (`FragmentActivity`) + Credential Manager passkeys, universal `#58A6FF` D-Pad/remote/mouse focus rings (including phones), TV overscan safe margins (`KD-65X7500F`-class), `uiMode\|density` DeX continuity, read-only **Android Auto** (`Monitor` & `Containers` tabs only) |
| **Legacy Fallback** | `EasySSH/`, `web/`, `proxy/` | Original WPF (`SSH.NET 2026.0.1`) and upstream Go/WASM reference kept intact |

## Key `v2.0.0` Features

- **1-Click Cross-OS Remote Desktop & Oracle XRDP Crash Fix:** Probes Linux/BSD (`xrdp` + `xorgxrdp` + `xfce4`), Windows (`TermService`), macOS Screen Sharing (VNC `:5900`), and Android Termux (VNC `:5900`), installs only missing packages, grants `xrdp` `ssl-cert` membership, isolates D-Bus (`unset DBUS_SESSION_BUS_ADDRESS SESSION_MANAGER XDG_SESSION_ID` + `exec dbus-run-session -- startxfce4`), adds Polkit colord rule, polls `:3389`, and opens native RDP or built-in VNC viewer (`@novnc/novnc` / `RfbClient`). **Web browsers keep Remote Desktop genuinely disabled (`data-xrdp-disabled="browser"`).**
- **Cloud-Synced Custom Environment Tags:** Reserved undeletable **`NONE`** (default for new hosts, hidden badge on host cards), **`DEV`**, **`STAGING`**, **`PROD`** (typed hostname confirm). Up to **8 unique custom tags** with strict 1-to-1 swatch ownership (`aqua`, `cyan`, `blue`, `indigo`, `violet`, `plum`, `orchid`, `pink` — zero hex/RGB pickers). Deleting a custom tag frees its color and moves matching hosts to `NONE`.
- **Opt-In App Lock & Passkeys:** Disabled by default (`Settings → App Lock`). Supports OS biometrics/PIN fallback, FIDO2/WebAuthn passkeys, and account password fallback with `0s / 60s / 300s / 900s` re-lock timeouts while keeping active sessions alive behind lock.
- **Session Timeouts:** Mandatory **5-minute Web browser inactivity auto-logout** (`60s` warning `[Stay Signed In]`, `BroadcastChannel` cross-tab sign-out) + configurable **Idle Remote Session Auto-Disconnect** (`5m / 10m / 15m / 30m / 1h / 2h / 4h / 8h / Never`, default `Never`, input-only reset, skips auto-reconnect, triggers Auto-Sync).
- **180-Day Retention Lifecycle:** Days 0–30 self-service Recycle Bin & deletion cancel; Days 31–180 Extended Archive & tracked restore/permanent-wipe requests; Day 181 automated purge. Configurable inactivity expiry (`30/60/90/180/365d max`) with bidirectional approval for `Never delete ↔ Auto-delete` (`5 requests / 30 min` rate limit).
- **Transparent 2-Section Legal Docs + In-App Renderers & Update Popup:** `docs/legal/{PRIVACY,EULA,TERMS}.md` and `/privacy`, `/eula`, `/tnc`, `/account/delete` present a plain-English **`In Simple Words (Non-Binding Summary)`** above the binding **`Legal, to Be Referred`**, plus an in-app **Legal & Privacy Updated** modal keyed on `LEGAL_VERSION = "2026-12-31.1"`. **Windows Desktop** fetches & sanitizes the live HTML inside an isolated `<iframe sandbox="">` modal (`LegalDocModal.tsx`); **Android** renders the live URLs inside a hardened Compose `WebView` dialog (`LegalDocDialog.kt` — JS/file/mixed-content disabled, in-dialog tab/link routing); **Web** opens native links directly as intended.
- **Adaptive Android + Universal D-Pad/Mouse Focus + Android Auto:** Fluid `BoxWithConstraints` layout across Phone/Tablet/Foldable/DeX/ChromeOS and arbitrary TVs (overscan safe margins). `#58A6FF` focus/hover rings on ALL Android devices including phones. Android Auto displays a connect-from-mobile message when disconnected, lock prompt when App Lock is engaged, and **only `Monitor` and `Containers` tabs** when connected (`TabTemplate` API 6+ with 2-row `ListTemplate` fallback).

## Live Endpoints

- **Primary API Base:** `https://api.pranavakshit.in/easyssh` (mounted alongside untouched GPS Cam Portal `/` → `:5000`)
- **Primary Health:** `https://api.pranavakshit.in/easyssh/healthz` (`{"legalVersion":"2026-12-31.1","status":"ok","version":"2.0.0"}`)
- **Legacy Web App & API:** `https://easyssh.pranavakshit.in/` & `https://easyssh.pranavakshit.in/healthz`
- **Legal Meta & Pages:** `/v1/legal/meta`, `/privacy`, `/eula`, `/tnc`, `/account/delete`
- **Android Asset Links:** `https://easyssh.pranavakshit.in/.well-known/assetlinks.json`

## Build & Test Commands

```powershell
# Release version bump helper (patch / minor / major + Android versionCode +1)
.\scripts\bump-version.ps1 -Bump major

# Rust workspace (core + desktop + server tests — 20/20 passing)
cargo test --workspace

# Shared Web/Desktop UI + cross-platform TypeScript/WebCrypto vault vector test
npm --prefix easyssh-ui ci
npm --prefix easyssh-ui run typecheck
npm --prefix easyssh-ui run build
node easyssh-ui/scripts/verify-vault-vectors.mjs

# Windows Native Desktop (sequential x64 then arm64 via Tauri CLI v2)
Set-Location easyssh-desktop
npx --yes @tauri-apps/cli@2 build
npx --yes @tauri-apps/cli@2 build --target aarch64-pc-windows-msvc

# Android Release-Signed Universal & Split APKs (arm64-v8a, armeabi-v7a, x86_64, universal)
Set-Location android-app
.\gradlew.bat testDebugUnitTest assembleRelease
```

### WSL2 Build Notes (FreeRDP 3.10.3 `.so` Native Libs & Linux `.deb` / `.AppImage`)

Prerequisites (installed once in WSL2 `Ubuntu`):
```bash
sudo apt update && sudo apt install -y build-essential cmake ninja-build nasm pkg-config unzip curl openjdk-17-jdk libwebkit2gtk-4.1-dev libgtk-3-dev libayatana-appindicator3-dev librsvg2-dev libssl-dev patchelf
./scripts/build-freerdp-android.sh
```
Third-party notices for the bundled Android native libraries live under `docs/legal/third-party/` (`FREERDP-APACHE-2.0.txt`, `OPENSSL-APACHE-2.0.txt`, `CJSON-MIT.txt`).

## Release Artifacts (`releases/`)

All historical (`1.1.0`, `1.1.1`, `2.0.0`, `2.0.1`) and current (`2.0.2` Android) binaries are retained side-by-side and indexed in `releases/SHA256SUMS.txt` (**34 entries**):

- **Latest Android (`v2.0.2`, `versionCode = 6` — Bundled Native FreeRDP `3.10.3` + `libeasyssh-freerdp.so` JNI Bridge + `SafFolderSyncHelper`):**
  - `releases/android/EasySSH-2.0.2-arm64-v8a.apk` (`18,864,206 bytes`, 7 `.so` libs, verified cold launch on Mi 11X `PID 823`, `256ms`, `0` crashes)
  - `releases/android/EasySSH-2.0.2-armeabi-v7a.apk` (`16,074,532 bytes`, 7 `.so` libs)
  - `releases/android/EasySSH-2.0.2-x86_64.apk` (`19,034,893 bytes`, 7 `.so` libs)
  - `releases/android/EasySSH-2.0.2-universal.apk` (`40,696,774 bytes`, 21 `.so` libs across all 3 ABIs)
- **Latest Windows & Linux (`v2.0.1` — In-App Legal Document Viewer):**
  - `releases/windows/x64/EasySSH_2.0.1_x64-setup.exe` (`5,168,710 bytes`)
  - `releases/windows/x64/EasySSH_2.0.1_x64-portable.exe` (`17,987,584 bytes`)
  - `releases/windows/arm64/EasySSH_2.0.1_arm64-setup.exe` (`4,687,869 bytes`)
  - `releases/windows/arm64/EasySSH_2.0.1_arm64-portable.exe` (`15,095,808 bytes`)
  - `releases/linux/EasySSH_2.0.1_amd64.deb` (`8,893,794 bytes`)
  - `releases/linux/EasySSH_2.0.1_amd64.AppImage` (`86,895,096 bytes`)
- **Retained Previous Releases:** `v2.0.1` Android (`vc=5`, 4 APKs), `v2.0.0` (`vc=4`, 8 binaries), `v1.1.1` (`vc=3`, 6 binaries), and `v1.1.0` (`vc=2`, 6 binaries).

## Security Highlights

- Zero telemetry, zero ads, zero external CDN fonts/scripts; CSP enforces **`script-src 'self'`** and allows `https://api.pranavakshit.in wss://api.pranavakshit.in`.
- Owner/admin configuration lives strictly in `/opt/easyssh/.env` (`chmod 600`) — never leaked in public HTML, legal docs, client bundles, or error responses (verified `LEAK_CHECK=CLEAN` across `/privacy`, `/eula`, `/tnc`, `/account/delete`).
- `android:allowBackup="false"`, `data_extraction_rules.xml`, `usesCleartextTraffic="false"`, toggleable `FLAG_SECURE`, opt-in runtime `RECORD_AUDIO`, SAF `ACTION_OPEN_DOCUMENT_TREE` (zero `MANAGE_EXTERNAL_STORAGE`).
- Loopback-only VNC WS→TCP bridge (`127.0.0.1:0`, 256-bit CSPRNG token, constant-time compare) and zero-logging SSRF-guarded `/ws/ssh` relay.
- Hardened Oracle VM container: non-root UID `10001`, `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges: true`, bound strictly to `127.0.0.1:8088`, daily atomic SQLite backup cron (`03:00 UTC`, `chmod 600`).
