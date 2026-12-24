# EasySSH Oracle VM Deployment Guide (`/opt/easyssh`)

- **Target Host:** `ssh oracle` (`141.148.207.232`, Ubuntu 24.04 ARM64 `aarch64`)
- **App URL:** `https://easyssh.pranavakshit.in`
- **Container Bind:** `127.0.0.1:8088` (not exposed directly to internet; Nginx terminates TLS)
- **Secrets Separation:**
  - `/opt/easyssh/.env` (`chmod 600`) holds `JWT_SECRET` and `TOTP_ENCRYPTION_KEY`
  - `/opt/easyssh/secrets/recovery_kms_key` (`chmod 400`) is stored **separately** from SQLite database backups in `/opt/easyssh/backups/` so a leaked DB dump alone cannot unwrap Easy Recovery vaults.
- **Nginx & Cloudflare:**
  - Uses `set_real_ip_from` + `CF-Connecting-IP` so rate limits target real callers behind Cloudflare Proxied.
  - `access_log off;` on `/ws/ssh`.
  - Strict CSP (self-hosted fonts/assets only), HSTS, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `nosniff`.
- **Legal & Deletion Endpoints:**
  - `/privacy` — Privacy Policy
  - `/eula` — End-User License Agreement
  - `/tnc` — Terms & Conditions
  - `/account/delete` — Account & Data Deletion instructions/API reference
  - `/healthz` — Container health check
