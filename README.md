# EasySSH

Unified, zero-telemetry, **1:1 feature-parity** SSH operations suite across **Windows Desktop**, **Web App**, and **Android**, backed by a self-hosted Rust server deployed at **`https://easyssh.pranavakshit.in`**.

Evolved from [ssheasy.com](https://ssheasy.com) (`https://github.com/pranavakshit/ssheasy`).

## Platforms & Architecture

| Platform | Directory / Endpoint | Stack |
|---|---|---|
| **Shared Core** | `easyssh-core/` | Rust crate: models, `EnvTag` (`PROD`/`STAGING`/`DEV`), `shell_quote`, strict validators, SSRF IP guard, Linux/Docker/Systemd/`~/.ssh/config` parsers, TOFU `known_hosts`, Argon2id + HKDF + AES-256-GCM vault crypto |
| **Shared UI (Desktop + Web)** | `easyssh-ui/` | React 18 + TypeScript + Vite + `@xterm/xterm` (Fit, Search, `http(s)://` WebLinks) + self-hosted `Inter` & `JetBrains Mono` (zero CDN egress) + `System / Light / Dark` theme engine |
| **Windows Native App** | `easyssh-desktop/` | Tauri v2 + `russh` direct TCP + `russh-sftp` + Windows DPAPI + `direct-tcpip` tunnels + `mstsc.exe` XRDP handoff (`target/release/easyssh-desktop.exe`) |
| **Web App & Sync/Relay Server** | `easyssh-server/` → `https://easyssh.pranavakshit.in` | Rust `axum` + `russh` + bundled SQLite WAL, deployed to **`/opt/easyssh`** on Oracle VM (`aarch64`) behind Nginx + Cloudflare + Certbot TLS |
| **Android App** | `android-app/` (`in.pranavakshit.easyssh`) | Kotlin + Jetpack Compose, native `Canvas` ANSI terminal emulator (`TerminalBuffer` + `AnsiParser` + extra-key bar), Keystore AES-256-GCM, Foreground `KeepAliveService`, read-only multi-page **Android Auto** monitor (`androidx.car.app`), `FLAG_SECURE`, BouncyCastle Ed25519 & Argon2id |
| **Legacy Fallback** | `EasySSH/`, `web/`, `proxy/` | Original WPF (`SSH.NET 2026.0.1`) and upstream Go/WASM reference kept intact |

## Feature Parity Overview

- **Themes:** `System` (default), `Light` (GitHub Light + readable Light ANSI), `Dark` (GitHub Dark + Tomorrow Night ANSI)
- **Profiles & Keys:** Full CRUD, Search, Group filters, `PROD`/`STAGING`/`DEV` tags, Jump Host, `Use sudo -n` toggle, `~/.ssh/config` import, built-in **Ed25519 Key Generator**, 1-click `authorized_keys` deploy, TOFU host key verification + 4-step handshake progress
- **Terminal:** Native `xterm-256color` PTY (`TIOCSWINSZ`), multi-tabs, Split View (Terminal + docked SFTP), `Ctrl+Shift+F` search, clickable `http(s)://` links, opt-in Multi-Host Broadcast (red banner), zero-auth TCP/:22 Diagnostics, Wake-on-LAN, redacted local transcript export; Android native `Canvas` emulator + sticky extra-key bar + pinch-zoom
- **Real-Time SFTP:** Breadcrumbs, path jump, filter, upload/drag-and-drop, download, mkdir, new file, rename, recursive delete, `chmod` (`rwx` + octal), inline remote text editor, **3s auto-refresh watcher** with pause toggle
- **Live Server Monitor:** Isolated exec poller (`2s/5s/10s/Pause`), OS/kernel/uptime, CPU + per-core bars + 60-pt sparklines, RAM/Swap, Disk mounts, Net RX/TX deltas, Listening Ports, GPU (`nvidia-smi`), Processes (`SIGTERM`/`SIGKILL` w/ `PROD` gate), Systemd (`Start/Stop/Restart` + `journalctl -n 100`), read-only Security Posture card
- **Docker / Podman:** Auto-detect runtime + `sudo -n`, explicit **Start / Stop / Restart** buttons on every container, Pause/Unpause, Remove (`PROD` gate), Shell tab, Logs (tail 200 + search/copy), Inspect (masked env vars w/ reveal), Compose Stacks, Images/Prune, Volumes
- **Tunnels, Snippets, Power & XRDP:** Saved `-L`/`-R`/`-D` forwards (direct on Desktop), Snippets (`Insert`/`Run`), Reboot/Shutdown (`PROD` typed hostname confirm), XRDP status/control, explicit command preview before install, `.rdp` download, Desktop `mstsc.exe` / Android `rdp://` handoff
- **Cloud Sync & Legal (Optional):** Dual-mode encryption (**Easy Recovery** default w/ upfront notice + isolated `chmod 400` KMS key ↔ atomic switch to **Zero-Knowledge**), optional RFC 6238 TOTP 2FA (replay rejection, ±1 skew, 5-try limit, 8 hashed backup codes), GDPR export, transactional hard delete, zero-logging SSRF-guarded `/ws/ssh` relay

## Live Endpoints (`easyssh.pranavakshit.in`)

- Web App: `https://easyssh.pranavakshit.in/`
- Health Check: `https://easyssh.pranavakshit.in/healthz`
- Privacy Policy: `https://easyssh.pranavakshit.in/privacy`
- EULA: `https://easyssh.pranavakshit.in/eula`
- Terms & Conditions: `https://easyssh.pranavakshit.in/tnc`
- Account & Data Deletion: `https://easyssh.pranavakshit.in/account/delete`

## Build & Test Commands

```powershell
# Rust workspace (core + desktop + server tests)
cargo test --workspace

# Shared Web/Desktop UI
Set-Location easyssh-ui; npm ci; npm run typecheck; npm run build

# Windows Native Desktop — Installer EXE (NSIS -> dist-windows/EasySSH_1.0.0_x64-setup.exe)
Set-Location easyssh-desktop\src-tauri; npx -y @tauri-apps/cli@2 build --bundles nsis

# Windows Native Desktop — Portable Standalone EXE (asks once for data folder -> remembers forever)
cargo build --release -p easyssh-desktop --features portable

# Android 32-bit (armeabi-v7a) + 64-bit (arm64-v8a) APKs + cross-platform crypto test (tests/vault_vectors.json)
Set-Location android-app
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
# Outputs: app-armeabi-v7a-debug.apk (32-bit) & app-arm64-v8a-debug.apk (64-bit) — minSdk 23 (Android 6.0+), phone/tablet/foldable/TV responsive UI

# Legacy WPF fallback
dotnet build EasySSH/EasySSH.csproj -c Release
```

## Security Highlights

- Zero telemetry, zero ads, zero external CDN fonts/scripts.
- `android:allowBackup="false"`, `data_extraction_rules.xml`, `usesCleartextTraffic="false"`, and toggleable `FLAG_SECURE`.
- Injection-safe remote commands (`easyssh_core::shell::shell_quote` + strict validators + `sudo -n`).
- Authenticated zero-logging `/ws/ssh` relay with strict `Origin` check (CSWSH defense), DNS-once SSRF blocking (loopback, RFC1918, IMDS `169.254.169.254`, CGNAT, IPv6 ULA/link-local/mapped-v4), 25s ping/pong, and Nginx `access_log off`.
- Hardened Oracle VM container: non-root UID `10001`, `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges: true`, bound strictly to `127.0.0.1:8088`, secrets separated (`/opt/easyssh/.env` `0600`, `/opt/easyssh/secrets/recovery_kms_key` `0400`).

> Legal templates in `docs/legal/` include placeholders (`[Entity Name]`, `[Jurisdiction]`, `[Grievance Officer]`) and an attorney-review notice prior to commercial distribution.
