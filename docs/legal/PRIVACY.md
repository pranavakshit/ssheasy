# EasySSH Privacy Policy

**Effective Date:** December 31, 2026  
**Legal Version:** `2026-12-31.1`  
**Product Version:** `2.0.1`  
**Web App:** `https://easyssh.pranavakshit.in`  
**API Endpoint:** `https://api.pranavakshit.in/easyssh`  
**Operator / Data Fiduciary:** Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India  
**Privacy & Grievance Contact:** Pranav Akshit — `pranav@pranavakshit.in` / `support@pranavakshit.in`

---

## In Simple Words (Non-Binding Summary)

> **Important Notice:** This "In Simple Words" section is provided strictly as a plain-English summary for readability. It is **not** a legal contract, creates **no** binding rights, obligations, representations, or warranties, and cannot be relied upon in any legal proceeding. If anything here differs from or is less complete than the formal section below, **"Legal, to Be Referred"** governs exclusively.

- **No tracking or ads:** EasySSH has zero ads, zero analytics trackers, zero crash-reporting telemetry, and never sells or shares your data.
- **Offline stays offline:** On Windows, Linux, and Android, if you don't sign in to cloud sync, your servers, SSH keys, and terminal traffic never touch our servers.
- **Cloud sync is encrypted:** If you opt in to cloud sync, your hosts, keys, custom environment tags, and settings are encrypted with AES-256-GCM before upload.
- **Passkeys & App Lock (off by default):** Optional biometrics stay 100% on your device; our server only stores FIDO2/WebAuthn public keys (never fingerprints or faces).
- **Opt-in Remote Desktop mic & folders:** Audio/mic and shared folders (via Android's system folder picker, where you pick or create a folder) go straight between your device and the SSH-tunneled machine you connect to — never stored on our servers.
- **Android Auto:** Strictly read-only `Monitor` and `Containers` tabs pulled locally from your phone's active session; nothing is sent to Google or EasySSH servers.
- **Session safety:** Web browser sessions sign out automatically after **5 minutes** of inactivity. You can also turn on optional **Auto-Disconnect** (`5 min` to `8 hours` or `Never`) for remote SSH/RDP/VNC sessions.
- **How long data is kept:**
  - Deleted hosts/keys stay recoverable in Recycle Bin for **30 days**; days **31–180** move to an extended archive where restoration or permanent wipe can be requested; day **181** permanently deletes them.
  - Requested account deletion lets you self-cancel for **30 days**; days **31–180** lock self-cancel while allowing a tracked restore or permanent wipe request; day **181** permanently erases your live account.
  - Inactive accounts auto-delete after your chosen interval (**`30`, `60`, `90`, `180`, or `365 days`**, default `365 days`). Switching to **`Never delete`** — or switching back to auto-delete afterwards — requires administrator approval (max **5 requests per 30 minutes**).
- **Zero-log relay:** Browser SSH connections run through `/ws/ssh` in memory with access logging turned off.
- **Updates:** Whenever these terms change, EasySSH shows a popup asking you to review and acknowledge the update.

---

## Legal, to Be Referred (Binding Terms)

### 1. Scope & Data Fiduciary
This Privacy Policy governs the EasySSH applications for **Windows 10/11 (`x64`/`arm64`)**, **Linux (`.deb`/`.AppImage`, including ChromeOS Crostini)**, **Android (adaptive single app for phones, tablets, foldables, Samsung DeX, Android Desktop Mode, Android TV, and ChromeOS)**, **Android Auto (read-only companion)**, and the **EasySSH Web App/PWA** at `https://easyssh.pranavakshit.in`, together with the API hosted at `https://api.pranavakshit.in/easyssh`. Data processing is performed by Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India ("Operator").

### 2. Zero Telemetry & Local Device Storage
EasySSH includes no third-party advertising SDKs, behavioral analytics, fingerprinting libraries, or crash-reporting telemetry. Local credentials and keys are encrypted using OS-provided facilities (Windows DPAPI on Windows, OS keyring/user-scoped storage on Linux, and `AndroidKeyStore` AES-256-GCM on Android). Android cloud backup is disabled (`android:allowBackup="false"` and strict extraction rules). Android Auto displays strictly read-only metrics (`Monitor` and `Containers` tabs) sourced from local device memory while the phone holds an active connection and transmits no server data to third parties.

### 3. Personal Data Processed Upon Opt-In
If you register an EasySSH account or use the Web SSH Relay:
1. **Account identifiers & security state:** Lowercase email address, Argon2id password verifier hash, creation timestamp, last-activity timestamp (`last_activity_at`), recovery mode (`easy_recovery` or `zero_knowledge`), inactivity auto-deletion interval (`inactivity_delete_days`), approval flag (`never_delete_approved`), and acknowledged legal version (`accepted_legal_version`).
2. **Encrypted vault blobs & snapshots:** Client-side AES-256-GCM encrypted archives (profiles, keys, known hosts, tunnels, snippets, custom environment tags, and preferences), retaining up to 10 encrypted snapshots.
3. **Optional 2FA & Passkey credentials:** Encrypted TOTP secret and replay-protection step counter, hashed single-use backup codes, and **public-key-only** FIDO2/WebAuthn passkey records (credential ID, COSE public key, sign counter, transport hints, device label). Biometric templates are never accessed by, transmitted to, or stored on EasySSH servers.
4. **Device & session records:** Device label, hashed refresh tokens, trusted-2FA device hashes, and expiration timestamps. Cookies issued under the API prefix are strictly scoped (`HttpOnly; Secure; SameSite=Strict`) and isolated from other services.
5. **Retention & lifecycle requests:** Tracked requests submitted for restoration, permanent wipe, `Never delete` exemption, or switching back to auto-delete (request type, status, optional note, requested target interval, timestamps), subject to a rate limit of **5 requests per account per rolling 30 minutes**.
6. **Ephemeral Web SSH Relay memory:** SSH credentials submitted via the browser client are transmitted solely inside the authenticated WSS payload, never placed in query strings, never persisted to disk, omitted from WebSocket access logs, and zeroized from memory after authentication.
7. **Network / Edge processing:** Public web and API domains are fronted by Cloudflare for DNS, TLS termination, and DDoS/WAF protection, which processes standard HTTP metadata (such as client IP address and user agent) under Cloudflare's own privacy policy.
8. **Transactional emails:** Sent solely for password resets, scheduled inactivity-deletion warnings, and retention-request alerts via Operator's self-hosted mail infrastructure.

### 4. Opt-In Permissions & Direct Device-to-Host Streams
- **Microphone redirection (`RECORD_AUDIO` on Android):** Disabled by default; requested at runtime only when explicitly enabled during an active Remote Desktop session. Audio flows solely between your device and the target SSH-tunneled host.
- **Folder sharing / syncing (`ACTION_OPEN_DOCUMENT_TREE` on Android / OS folder picker on Desktop):** Disabled by default; restricted solely to a folder you select or create via the system picker. EasySSH does not request broad filesystem permissions and does not upload shared folder contents to EasySSH servers.
- **Clipboard & history:** Optional 10-item clipboard history resides strictly in volatile memory (never persisted to disk), honors auto-clear settings, and can be disabled per Remote Desktop session.

### 5. Dual-Mode Encryption Disclosure
- **Easy Recovery (Default):** The vault Data Encryption Key (DEK) is wrapped by your password-derived key and separately wrapped by an isolated server recovery key stored apart from database backups. Because password recovery can unwrap encrypted data, Operator does not claim blind zero-knowledge guarantees while Easy Recovery is active.
- **Zero-Knowledge Mode:** Switching to Zero-Knowledge permanently deletes the server-wrapped DEK. Thereafter, only your password or 24-character Recovery Key can decrypt cloud backups; lost credentials cannot be recovered by Operator.

### 6. Retention, Extended Archive & Permanent Erasure Schedule
- **Recycle Bin items (profiles & SSH keys):**
  - **Days 0–30:** Recoverable in the active Recycle Bin (self-service restore or early permanent purge).
  - **Days 31–180:** Moved to Extended Archive; restoration or immediate permanent wipe may be requested.
  - **Day 181+:** Automatically and permanently purged (`purged = true`, ciphertext/secrets cleared).
- **User-requested account deletion:**
  - **Days 0–30:** Active sessions pause immediately; user may sign in to view the countdown and self-cancel deletion (`POST /v1/account/cancel-deletion`).
  - **Days 31–180:** Self-service cancellation locks; user may submit a tracked **Request Restoration** or **Request Permanent Wipe** request.
  - **Day 181+:** Automated database transaction permanently erases all live rows linked to the account.
- **Configurable inactivity auto-deletion:** Non-scheduled accounts default to **365 days** of inactivity (`last_activity_at`). Standard users may choose **`30`, `60`, `90`, `180`, or `365 days`**. Requesting **`Never delete`** — and switching back from an approved **`Never delete`** state to an auto-deletion interval — both require Operator approval (max **5 requests per account per 30 minutes**). Courtesy warning emails are attempted before expiry when email delivery is configured.
- **Disaster-recovery backups:** Encrypted/restricted compressed database snapshots automatically age out within **14 days** after live deletion completes.
- **Web session expiry:** Browser sessions automatically sign out after **5 minutes** of user inactivity.

### 7. Legal Bases, Rights & Limitations
Processing relies on user consent and contract performance strictly to deliver requested features. Operator does not sell or rent personal data. Users may export data (`GET /v1/account/export` or offline `.easyssh` backups), update settings, revoke sessions/passkeys, or submit deletion/grievance requests to `pranav@pranavakshit.in` (handled within timelines under India's DPDP Act 2023 and applicable GDPR/CCPA rights). To the fullest extent permitted by law, Operator shall not be liable for losses caused by third-party networks, Cloudflare outages, user-managed SSH targets, compromised client devices, or lost Zero-Knowledge recovery keys.

### 8. Policy Updates & Age Requirement
EasySSH is intended for users aged 18+ (or the age of majority in their jurisdiction). Material updates increment `LEGAL_VERSION`, are published at `https://easyssh.pranavakshit.in/privacy`, and trigger an in-app acknowledgment prompt across clients before continued synced use.
