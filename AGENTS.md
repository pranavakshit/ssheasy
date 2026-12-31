# EasySSH Workspace Rules

## Release Versioning & Binary Retention
- **Every release rebuild or server redeploy MUST bump the version** using `.\scripts\bump-version.ps1 -Bump <patch|minor|major>`:
  - `patch` (`x.y.(z+1)`): bug fixes, security patches, small polish.
  - `minor` (`x.(y+1).0`): new backward-compatible features or UI redesigns.
  - `major` (`(x+1).0.0`): breaking protocol, vault schema, or architectural changes.
  - Android `versionCode` ALWAYS increments (`N -> N+1`) on every release build.
- **Single-source runtime versions:** never hardcode version strings in server `/healthz`, UI headers, or Android client headers (`env!("CARGO_PKG_VERSION")`, Vite `__EASYSSH_VERSION__`, Android `BuildConfig.VERSION_NAME`).
- **Keep previous release binaries alongside new ones in `releases/`** (never delete prior versioned `.exe` or `.apk` artifacts when cutting a new version), and regenerate `releases/SHA256SUMS.txt` covering every binary under `releases/` (excluding `SHA256SUMS.txt` itself).
- **Build tooling:** always build Windows desktop binaries sequentially via `npx --yes @tauri-apps/cli@2 build` (`x64` then `arm64`, copying from root `target/release/` and `target/aarch64-pc-windows-msvc/release/`).

## Security & Git Hygiene
- **Never `git push`** unless explicitly instructed by the user. Commit locally on `master`.
- Never log, echo, or commit secrets (`release.keystore`, `keystore.properties`, `.env`, `recovery_kms_key`).
- Keep `architecture.puml` title constant (`title EasySSH`) with a unique hex color per arrow, updated after implementation & verification complete.
- Never allow browser Web clients to expose enabled/bypassable XRDP controls (`!transport.isDesktop` must remain truly disabled with no bound handlers).
