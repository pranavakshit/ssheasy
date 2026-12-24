# EasySSH Privacy Policy

> **Attorney Review Notice:** This document is a comprehensive operational privacy policy aligned with India's Digital Personal Data Protection Act, 2023 (DPDP Act), the EU/UK General Data Protection Regulation (GDPR), the California Consumer Privacy Act / CPRA (CCPA), and Google Play Data Safety & Account Deletion requirements. It must be reviewed by licensed legal counsel before broad commercial release.

**Effective Date:** December 24, 2026  
**Service / Product:** EasySSH (`https://easyssh.pranavakshit.in`)  
**Operator / Data Fiduciary:** Pranav Akshit (`[Entity Legal Name]`, `[Street Address, City, State, Country]`)  
**Privacy & Grievance Contact:** `support@pranavakshit.in` (`[Grievance Officer Name]`)

## 1. Zero-Telemetry Guarantee
EasySSH collects **zero** advertising identifiers, **zero** behavioral analytics, **zero** third-party trackers, and **zero** crash-reporting SDK telemetry across Windows, Web, and Android.

- **Signed-out Desktop & Android usage:** Your connection profiles, SSH keys, passphrases, known hosts, and terminal traffic never leave your device except directly to the SSH servers you explicitly connect to.
- **Android Auto-Backup disabled:** `android:allowBackup="false"` and strict `data_extraction_rules.xml` prevent Google Drive from copying your SSH keys or local vault.

## 2. Data We Process (Only When You Opt In)
If you create an optional EasySSH cloud account (`https://easyssh.pranavakshit.in`) for cross-device encrypted sync or use the Web SSH Relay (`/ws/ssh`):

1. **Account identifiers:** Email address (lowercase trimmed), Argon2id password verifier hash, account creation timestamp, recovery mode (`easy_recovery` or `zero_knowledge`).
2. **Encrypted vault blobs:** Client-side AES-256-GCM encrypted archives containing your synced profiles, keys, known hosts, tunnels, snippets, and preferences (up to the latest 10 encrypted snapshots).
3. **Optional 2FA metadata:** Encrypted TOTP secret (AES-256-GCM under server `TOTP_ENCRYPTION_KEY`), replay-protection counter (`last_totp_step`), and SHA-256 hashes of single-use backup codes.
4. **Device & session metadata:** Active device label, hashed refresh tokens, and expiration timestamps.
5. **Ephemeral Web SSH Relay memory:** When using the browser client at `https://easyssh.pranavakshit.in`, SSH credentials travel **only** in the first authenticated WSS message, are never placed in URL query strings, are never written to disk or Nginx access logs (`access_log off` on `/ws/ssh`), and are zeroized in memory after authentication.

## 3. Dual-Mode Encryption Tradeoff (Transparent Disclosure)
- **Easy Recovery (Default):** Your 256-bit Data Encryption Key (DEK) is wrapped by your password-derived KEK **and** separately wrapped by an isolated server recovery key (`chmod 400`, stored apart from SQLite database backups). This allows password resets without wiping cloud backups, which means the server operator holding both the database and the isolated recovery key could technically unwrap backups to fulfill recovery.
- **Zero-Knowledge Mode (Switchable Anytime):** Switching to Zero-Knowledge atomically deletes the server-wrapped DEK from our database. After switching, only your password or 24-character Recovery Key can decrypt your backups; forgotten credentials without your Recovery Key cannot be recovered by anyone.

## 4. Legal Bases & Rights (DPDP Act 2023 / GDPR / CCPA)
- **Consent & Contract Performance:** Data processing occurs solely to provide optional encrypted sync, optional 2FA, and the Web SSH relay requested by you.
- **No Sale or Sharing:** We never sell, rent, or share personal data with advertisers or data brokers.
- **Your Rights:**
  - **Access & Portability:** Download a machine-readable JSON export of your account record and encrypted vault via **Account → Export Data** (`GET /v1/account/export`).
  - **Correction & Mode Switching:** Update recovery mode or rotate keys anytime in Account settings.
  - **Erasure / Hard Deletion:** Permanently delete your vault (`DELETE /v1/vault`) or your entire account (`DELETE /v1/account` or `https://easyssh.pranavakshit.in/account/delete`). Hard deletion runs inside a single database transaction and removes your user row, vault, all snapshots, sessions, refresh tokens, device entries, and 2FA secrets immediately.
  - **Grievance Redressal:** Contact `support@pranavakshit.in`. We respond within timelines required by DPDP Act 2023 and GDPR (typically within 30 days).

## 5. Retention & Security Measures
- Active account data is retained until you request deletion.
- Expired refresh sessions are purged automatically.
- All traffic is encrypted with TLS (HTTPS/WSS), strict `HttpOnly; Secure; SameSite=Strict` refresh cookies, SSRF IP filtering, origin checks, and rate limiting.
- Encrypted SQLite database backups are stored separately from the isolated `RECOVERY_KMS_KEY`.

## 6. Children's Privacy & Changes
EasySSH is intended for developers and system administrators aged 18+ (or the legal age of consent in your jurisdiction). Updates to this policy will be posted at `https://easyssh.pranavakshit.in/privacy` with an updated Effective Date.
