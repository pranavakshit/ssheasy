# EasySSH Privacy Policy

**Effective Date:** December 24, 2026  
**Version:** 1.1.0  
**Service / Product:** EasySSH (`https://easyssh.pranavakshit.in`)  
**Operator / Data Fiduciary:** Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India  
**Privacy & Grievance Contact (Grievance Officer):** Pranav Akshit — `pranav@pranavakshit.in`

## 1. Zero-Telemetry Guarantee
EasySSH collects **zero** advertising identifiers, **zero** behavioral analytics, **zero** third-party trackers, and **zero** crash-reporting SDK telemetry across Windows, Web, and Android.

- **Signed-out Desktop & Android usage:** Your connection profiles, SSH keys, passphrases, known hosts, and terminal traffic never leave your device except directly to the SSH servers you explicitly connect to.
- **Android Auto-Backup disabled:** `android:allowBackup="false"` and strict `data_extraction_rules.xml` prevent Google Drive from copying your SSH keys or local vault.
- **Android Auto read-only monitor:** Server statistics shown in Android Auto are read strictly from local device memory (`SessionHub`) of an active SSH session on your phone; zero telemetry or server data is sent to Google or EasySSH servers.
- **Local encrypted storage:** Desktop credentials are protected with Windows DPAPI (or inside your chosen portable data directory); Android keys are protected using `AndroidKeyStore` AES-256-GCM.

## 2. Data We Process (Only When You Opt In)
If you create an optional EasySSH cloud account (`https://easyssh.pranavakshit.in`) for cross-device encrypted sync or use the Web SSH Relay (`/ws/ssh`):

1. **Account identifiers:** Email address (lowercase trimmed), Argon2id password verifier hash, account creation timestamp, recovery mode (`easy_recovery` or `zero_knowledge`).
2. **Encrypted vault blobs:** Client-side AES-256-GCM encrypted archives containing your synced profiles, keys, known hosts, tunnels, snippets, and preferences (up to the latest 10 encrypted snapshots).
3. **Optional 2FA metadata:** Encrypted TOTP secret (AES-256-GCM under server `TOTP_ENCRYPTION_KEY`), replay-protection counter (`last_totp_step`), and SHA-256 hashes of single-use backup codes.
4. **Device & session metadata:** Active device label, hashed refresh tokens, and expiration timestamps.
5. **Ephemeral Web SSH Relay memory:** When using the browser client at `https://easyssh.pranavakshit.in`, SSH credentials travel **only** in the first authenticated WSS message, are never placed in URL query strings, are never written to disk or Nginx access logs (`access_log off` on `/ws/ssh`), and are zeroized in memory after authentication.
6. **Edge / Network processing (Cloudflare):** `https://easyssh.pranavakshit.in` is fronted by Cloudflare for TLS termination, DNS, and DDoS/WAF protection, which processes standard HTTP request metadata (such as visitor IP address and user agent) under Cloudflare's privacy policy. Standard non-WebSocket HTTP requests may appear briefly in server logs; `/ws/ssh` disables access logging.
7. **Transactional password-reset emails:** Only when you explicitly request a password reset, a one-time reset link is sent via our self-hosted mail server (`mail.pranavakshit.in`).

## 3. Dual-Mode Encryption Tradeoff (Transparent Disclosure)
- **Easy Recovery (Default):** Your 256-bit Data Encryption Key (DEK) is wrapped by your password-derived KEK **and** separately wrapped by an isolated server recovery key (`chmod 400`, stored apart from SQLite database backups). This allows password resets without wiping cloud backups, which means the server operator holding both the database and the isolated recovery key could technically unwrap backups to fulfill recovery.
- **Zero-Knowledge Mode (Switchable Anytime):** Switching to Zero-Knowledge atomically deletes the server-wrapped DEK from our database. After switching, only your password or 24-character Recovery Key can decrypt your backups; forgotten credentials without your Recovery Key cannot be recovered by anyone.

## 4. Legal Bases & Rights (DPDP Act 2023 / GDPR / CCPA)
- **Consent & Contract Performance:** Data processing occurs solely to provide optional encrypted sync, optional 2FA, password-reset email delivery, and the Web SSH relay requested by you.
- **No Sale or Sharing:** We never sell, rent, or share personal data with advertisers or data brokers.
- **Your Rights:**
  - **Access & Portability:** Download a machine-readable JSON export of your account record and encrypted vault via **Account → Export Data** (`GET /v1/account/export`), or export offline `.easyssh` encrypted backups anytime.
  - **Correction & Mode Switching:** Update recovery mode or rotate keys anytime in Account settings.
  - **Erasure / Delayed Hard Deletion (30-Day Grace Period):** Request deletion of your vault (`DELETE /v1/vault`) or your entire account (`DELETE /v1/account` or `https://easyssh.pranavakshit.in/account/delete`). Account deletion immediately revokes active sessions/trusted 2FA devices and schedules permanent deletion **30 days** later; signing back in during that window lets you view the live `dd:hh:mm:ss` countdown and cancel deletion if desired. Once the 30-day timer expires, a single database transaction permanently erases your user row, vault, snapshots, sessions, refresh tokens, device entries, and 2FA secrets. Deleted Hosts and SSH Keys inside your vault are likewise held in a recoverable Recycle Bin for 30 days (unless you purge them permanently earlier).
  - **Grievance Redressal:** Contact Pranav Akshit at `pranav@pranavakshit.in`. We respond within timelines required by India's DPDP Act 2023 and GDPR (typically within 30 days).

## 5. Retention & Security Measures
- Active account data is retained until you request deletion; expired refresh sessions are purged automatically, and accounts with expired 30-day deletion requests are purged automatically.
- **Database backups:** Automated compressed SQLite snapshots (`chmod 600`, stored apart from the isolated `recovery_kms_key`) are retained for **14 days** for disaster recovery on our self-hosted Oracle Cloud VM. Live records are erased when the 30-day deletion window expires; prior database snapshots age out automatically within 14 days thereafter.
- All client-server traffic is encrypted with TLS (HTTPS/WSS), strict `HttpOnly; Secure; SameSite=Strict` refresh cookies, SSRF IP filtering, origin checks, and rate limiting.

## 6. Children's Privacy & Changes
EasySSH is intended for developers and system administrators aged 18+ (or the legal age of consent in your jurisdiction). Updates to this policy will be posted at `https://easyssh.pranavakshit.in/privacy` with an updated Effective Date.
