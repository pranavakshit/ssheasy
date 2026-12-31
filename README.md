# EasySSH

Unified, zero-telemetry, **1:1 feature-parity** SSH operations suite (**v1.1.1**, Android `versionCode = 3`) across **Windows Desktop**, **Web App**, and **Android**, backed by a self-hosted Rust server deployed at **`https://easyssh.pranavakshit.in`**.

Evolved from [ssheasy.com](https://ssheasy.com) (`https://github.com/pranavakshit/ssheasy`).

## Platforms & Architecture

| Platform | Directory / Endpoint | Stack |
|---|---|---|
| **Shared Core** | `easyssh-core/` | Rust crate: models (`30d` Recycle Bin tombstones/purged markers), `EnvTag` (`PROD`/`STAGING`/`DEV`), `shell_quote`, strict validators, SSRF IP guard, Linux/Docker/Systemd/`~/.ssh/config` parsers, TOFU `known_hosts`, Argon2id + HKDF + AES-256-GCM vault crypto, timestamp-free canonical vault SHA-256 |
| **Shared UI (Desktop + Web)** | `easyssh-ui/` | React 18 + TypeScript + Vite (`__EASYSSH_VERSION__`) + `@xterm/xterm` (Fit, Search, `http(s)://` WebLinks) + self-hosted `Inter` & `JetBrains Mono` + in-memory `authStore` + `@noble/hashes` Argon2id / WebCrypto `vaultCrypto` + `syncEngine` + `webSecureCache` (non-extractable IndexedDB key + encrypted cache) + L→R shimmer `Skeleton` components + `Win / 07`/`08`/`09` Monitor & Containers overlays + `System / Light / Dark` theme engine |
| **Windows Native App** | `easyssh-desktop/` | Tauri v2 + `russh` direct TCP (`5s × 2` keepalive) + `russh-sftp` + Windows DPAPI (`vault_local.json`, sync secret, tokens) + `30d` Recycle Bin + `WindowEvent::CloseRequested` sync modal + `direct-tcpip` tunnels + `mstsc.exe` XRDP handoff; shipped as **NSIS Installer** & **Portable Standalone** (`x64` & `arm64`) |
| **Web App & Sync/Relay Server** | `easyssh-server/` → `https://easyssh.pranavakshit.in` | Rust `axum` + strict Tauri/Origin CORS preflight (`OPTIONS 204`) + `russh` (`5s × 2` keepalive) + `russh-sftp` (`/ws/ssh` PTY/Exec/SFTP relay + `POST /v1/relay/diagnose`) + `lettre` SMTPS reset mail (`docker-mailserver:15.1.0`) + bundled SQLite WAL + `30d` scheduled account deletion & hourly purge worker + daily atomic backup cron, deployed to **`/opt/easyssh`** on Oracle VM (`aarch64`) behind Nginx + Cloudflare + Certbot TLS |
| **Android App** | `android-app/` (`in.pranavakshit.easyssh`, `v1.1.1`, `versionCode=3`) | Kotlin + Jetpack Compose (`BuildConfig.VERSION_NAME`), R8-minified/shrunk release-signed split APKs (`armeabi-v7a` + `arm64-v8a`), SSHJ (`5s` keepalive + local forwarding `127.0.0.1:<port> -> :3389` for `rdp://`), native `Canvas` ANSI terminal, L→R `shimmerEffect` skeletons, Keystore AES-256-GCM (creds, keys, sync secret, tokens), Foreground `KeepAliveService`, step-by-step Back + 4-option Exit dialog, `30d` Recycle Bin, read-only **Android Auto** monitor (`androidx.car.app`), `FLAG_SECURE`, BouncyCastle Ed25519/Argon2id Cloud Sync + SAF `.easyssh` backup |
| **Legacy Fallback** | `EasySSH/`, `web/`, `proxy/` | Original WPF (`SSH.NET 2026.0.1`) and upstream Go/WASM reference kept intact |

## Feature Parity Overview

- **Themes:** `System` (default), `Light` (GitHub Light + readable Light ANSI), `Dark` (GitHub Dark + Tomorrow Night ANSI)
- **Profiles & Keys:** Full CRUD, Search, Group filters, `PROD`/`STAGING`/`DEV` tags, Jump Host, `Use sudo -n` toggle, `~/.ssh/config` import, built-in **Ed25519 Key Generator**, 1-click `authorized_keys` deploy, TOFU host key verification + 4-step handshake progress
- **Terminal & Quick Disconnect:** Native `xterm-256color` PTY (`TIOCSWINSZ`), multi-tabs, Split View (Terminal + docked SFTP), `Ctrl+Shift+F` search, clickable `http(s)://` links, opt-in Multi-Host Broadcast (red banner), red **`Disconnect`** buttons on active host cards and top-right in Terminal (triggering auto-sync on disconnect), **`5s × 2` keepalive (`~10s` dead-link detection)** with inline amber **`Reconnecting (Xs)`** and red **`Disconnected`** pills in tab pills, host cards, and Android TopAppBar, **6-attempt auto-reconnect (`1s → 2s → 4s → 8s → 16s → 32s`)** with **Reconnect Now / Cancel** banner, specific deduplicated disconnect reasons, Fail2Ban/TOFU no-retry guard, preserved scrollback, TCP/:22 Diagnostics, Wake-on-LAN, redacted local transcript export; Android native `Canvas` emulator + sticky extra-key bar + pinch-zoom + 1:1 reconnect parity
- **Real-Time SFTP:** Breadcrumbs, path jump, filter, upload/drag-and-drop, download, mkdir, new file, rename, recursive delete, `chmod` (`rwx` + octal), inline remote text editor, **L→R shimmer skeleton loaders** on directory load & file read (silent `3s` auto-refresh watcher never flickers) *(Web relay caps single-file binary transfers at 8 MB)*
- **Live Server Monitor (`Win / 07` & `Win / 08` + Overlays):** Isolated exec poller (`2s/5s/10s/Pause`), top 4-card KPI strip (`SYSTEM`, `UPTIME`, `LOGGED USERS`, `GPU`), equal-height CPU (with per-core bars) & Memory/Swap sparkline cards, bounded scrollable Disk Mounts and Network RX/TX + Listening Ports cards (aggregate rates, active traffic sorted first), split Processes (`SIGTERM`/`SIGKILL` w/ `PROD` gate) & scrollable Systemd units + inline **`journalctl -u <unit> -n 100`** pane, Security Posture card, and **click-to-expand detail overlays** on every card and row across Desktop, Web, and Android
- **Docker / Podman (`Win / 09` + L→R Skeletons):** Auto-detect runtime + `sudo -n`, horizontal container status cards with explicit **Start / Stop / Restart / Shell / Logs / Inspect** actions, inline live **Logs preview** (`FOLLOW ON` + `Open Exec Shell →`), Pause/Unpause, Remove (`PROD` gate), Compose Stacks, Images/Prune, Volumes, click-to-expand Container detail overlay, and L→R shimmer skeletons while fetching
- **Tunnels, Snippets, Power & XRDP:** Saved `-L`/`-R`/`-D` forwards (direct on Desktop/Android; copyable `ssh` commands on Web), Snippets (`Insert`/`Run`), Reboot/Shutdown (`PROD` typed hostname confirm). On **Web browsers**, the XRDP card is greyed out and genuinely disabled (`disabled` attrs, zero bound handlers, transport guards) prompting users to download the Windows or Android app. **Windows Desktop** uses native loopback `russh` tunnels (`mstsc.exe`) and **Android** establishes an SSHJ `127.0.0.1:<localPort> -> 127.0.0.1:3389` tunnel before launching `rdp://`, with reviewed cross-distro XRDP install executed safely in the interactive Terminal PTY on both native apps.
- **Account Gate, Persistent Sessions, Auto-Sync, Recycle Bin & Delayed Deletion:** Default Login/Signup screen across Web, Windows Desktop, and Android (with **Continue Offline (Local Only)** on Desktop & Android). Access tokens stay strictly in RAM; sessions persist cleanly via `HttpOnly; SameSite=Strict; Secure` cookies (Web), **Windows DPAPI** (`auth_*` & `vault_*` IPC, Desktop), **Browser IndexedDB encrypted with a non-extractable WebCrypto `CryptoKey`** (Web, zero plaintext in `localStorage`), and **Android Keystore AES-256-GCM** (`AuthSessionStore`, Android). Automatic two-way **Argon2id + HKDF-SHA256 + AES-256-GCM** Cloud Sync runs at launch, every **30 minutes**, on SSH disconnect, and at graceful exit (`Exiting EasySSH` / `Syncing with cloud…`, zero outbound calls when signed out/offline/pending deletion); always saves local state first on mutations and force-close/`onStop()`/`pagehide`. Compares timestamp-free canonical SHA-256 hashes across Rust/TypeScript/Kotlin (`f5ded453...` verified in `tests/vault_vectors.json`) and opens an explicit **Keep Local Version vs Keep Cloud Version** conflict dialog showing both current device local time and original save timezone whenever they differ. Soft-deletes Hosts and SSH Keys into a **30-day Recycle Bin** (Restore or immediate scrubbed Permanent Delete). Account deletion via `DELETE /v1/account` enters a **30-day scheduled grace period** showing a live `dd:hh:mm:ss left` countdown screen with **Cancel Deletion & Restore Account** (`POST /v1/account/cancel-deletion`) before permanent purge. Android preserves Home/Recents backgrounding (`KeepAliveService`) and routes Back step-by-step to `Hosts` before opening a 4-option Exit dialog (`Keep Running in Background`, `Sync & Exit`, `Exit`, `Cancel`). Includes optional TOTP 2FA QR (`qrcode.react` / ZXing), 30-day trusted devices, 8 backup codes, 30s clipboard auto-clear, SMTPS reset links (`mail.pranavakshit.in:465`), `.easyssh` offline export/import, and GDPR export.

## Live Endpoints (`easyssh.pranavakshit.in`)

- Web App: `https://easyssh.pranavakshit.in/`
- Health Check: `https://easyssh.pranavakshit.in/healthz` (`{"status":"ok","version":"1.1.1"}`)
- Privacy Policy: `https://easyssh.pranavakshit.in/privacy`
- EULA: `https://easyssh.pranavakshit.in/eula`
- Terms & Conditions: `https://easyssh.pranavakshit.in/tnc`
- Account & Data Deletion: `https://easyssh.pranavakshit.in/account/delete`

## Build & Test Commands

```powershell
# Release version bump helper (patch / minor / major + Android versionCode +1)
.\scripts\bump-version.ps1 -Bump patch

# Rust workspace (core + desktop + server tests)
cargo test --workspace

# Shared Web/Desktop UI + cross-platform TypeScript/WebCrypto vault vector test
npm --prefix easyssh-ui ci
npm --prefix easyssh-ui run typecheck
npm --prefix easyssh-ui run build
node easyssh-ui/scripts/verify-vault-vectors.mjs

# Windows Native Desktop — Installer EXE (ALWAYS use Tauri CLI so custom-protocol embeds easyssh-ui/dist!)
Set-Location easyssh-desktop
npx --yes @tauri-apps/cli@2 build --bundles nsis

# Windows Native Desktop — Portable Standalone EXE (embeds easyssh-ui/dist + first-launch folder picker)
Set-Location easyssh-desktop
npx --yes @tauri-apps/cli@2 build --no-bundle --features portable

# Windows ARM64 cross-compile (requires VS Build Tools 2019 VC.Tools.ARM64 + rustup target add aarch64-pc-windows-msvc)
npx --yes @tauri-apps/cli@2 build --target aarch64-pc-windows-msvc --bundles nsis
npx --yes @tauri-apps/cli@2 build --target aarch64-pc-windows-msvc --no-bundle --features portable

# Android Release-Signed, R8-Minified 32-bit (armeabi-v7a) + 64-bit (arm64-v8a) APKs
# Requires gitignored android-app/release.keystore + android-app/keystore.properties (or EASYSSH_KEYSTORE_* env vars)
Set-Location android-app
.\gradlew.bat testDebugUnitTest assembleRelease
# Outputs: app-armeabi-v7a-release.apk & app-arm64-v8a-release.apk (5.54 MB each, minSdk 23, non-debuggable)

# Legacy WPF fallback
dotnet build EasySSH/EasySSH.csproj -c Release
```

## Release Artifacts (`releases/`)

All historical and current versioned binaries are retained side-by-side and indexed in `releases/SHA256SUMS.txt`:

- **Latest (`v1.1.1`, Android `versionCode = 3`):**
  - `releases/windows/x64/EasySSH_1.1.1_x64-setup.exe` (`4.96 MB` / `4,961,688 bytes`)
  - `releases/windows/x64/EasySSH_1.1.1_x64-portable.exe` (`17.18 MB` / `17,176,064 bytes`, PE `0x8664`, embedded UI assets)
  - `releases/windows/arm64/EasySSH_1.1.1_arm64-setup.exe` (`4.51 MB` / `4,507,772 bytes`)
  - `releases/windows/arm64/EasySSH_1.1.1_arm64-portable.exe` (`14.46 MB` / `14,462,464 bytes`, PE `0xAA64` ARM64, embedded UI assets)
  - `releases/android/EasySSH-1.1.1-arm64-v8a.apk` (`5.54 MB` / `5,540,525 bytes`, V2 release-signed, R8-minified, non-debuggable)
  - `releases/android/EasySSH-1.1.1-armeabi-v7a.apk` (`5.54 MB` / `5,540,525 bytes`, V2 release-signed, R8-minified, non-debuggable)
- **Previous (`v1.1.0`, Android `versionCode = 2`):**
  - `releases/windows/x64/EasySSH_1.1.0_x64-setup.exe` (`4.96 MB` / `4,957,403 bytes`)
  - `releases/windows/x64/EasySSH_1.1.0_x64-portable.exe` (`17.17 MB` / `17,168,384 bytes`, PE `0x8664`, embedded UI assets)
  - `releases/windows/arm64/EasySSH_1.1.0_arm64-setup.exe` (`4.50 MB` / `4,499,914 bytes`)
  - `releases/windows/arm64/EasySSH_1.1.0_arm64-portable.exe` (`14.46 MB` / `14,456,320 bytes`, PE `0xAA64` ARM64, embedded UI assets)
  - `releases/android/EasySSH-1.1.0-arm64-v8a.apk` (`5.48 MB` / `5,484,777 bytes`, V2 release-signed, R8-minified, non-debuggable)
  - `releases/android/EasySSH-1.1.0-armeabi-v7a.apk` (`5.48 MB` / `5,484,777 bytes`, V2 release-signed, R8-minified, non-debuggable)
- `releases/SHA256SUMS.txt` (12 entries covering both `1.1.0` and `1.1.1`)

## Security Highlights

- Zero telemetry, zero ads, zero external CDN fonts/scripts; `theme-init.js` externalized so CSP enforces **`script-src 'self'`** (zero `'unsafe-inline'`, zero `'wasm-unsafe-eval'`).
- Single authoritative security header emitter in Nginx (`proxy_hide_header` eliminates duplicate Axum headers).
- `android:allowBackup="false"`, `data_extraction_rules.xml`, `usesCleartextTraffic="false"`, toggleable `FLAG_SECURE`, release signingConfig + R8 shrinking, and gitignored keystore.
- Injection-safe remote commands (`easyssh_core::shell::shell_quote` + strict validators + `sudo -n` on both Rust and Web `opsCommands.ts`).
- Authenticated zero-logging `/ws/ssh` relay with strict `Origin` check (CSWSH `403`), DNS-once SSRF blocking (loopback, RFC1918, IMDS `169.254.169.254`, CGNAT, IPv6 ULA/link-local/mapped-v4), 25s ping/pong, and Nginx `access_log off`.
- Hardened Oracle VM container: non-root UID `10001`, `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges: true`, bound strictly to `127.0.0.1:8088`, secrets separated (`/opt/easyssh/.env` `0600`, `/opt/easyssh/secrets/recovery_kms_key` `0400`).
- Daily atomic SQLite online backup cron (`/etc/cron.d/easyssh-backup`, `03:00 UTC`, `PRAGMA integrity_check`, `chmod 600` `.db.gz`, 14-day retention) strictly excluding `recovery_kms_key`.
- Published legal docs at `/privacy`, `/eula`, and `/tnc` for **Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India** (`pranav@pranavakshit.in`).
