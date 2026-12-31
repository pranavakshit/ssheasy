# EasySSH End-User License Agreement (EULA)

**Effective Date:** December 31, 2026  
**Legal Version:** `2026-12-31.1`  
**Product Version:** `2.0.2`  
**Supported Clients:** Windows 10/11 (`x64`/`arm64`), Linux (`.deb`/`.AppImage`), Android (Phone, Tablet, Foldable, Samsung DeX, Desktop Mode, Android TV, ChromeOS), Android Auto (read-only companion), and Web PWA (`https://easyssh.pranavakshit.in`)  
**Licensor:** Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India  
**Support Contact:** `pranav@pranavakshit.in` / `support@pranavakshit.in`

---

## In Simple Words (Non-Binding Summary)

> **Important Notice:** This "In Simple Words" section is a plain-English summary for readability only. It is **not** a legal contract, creates **no** rights, obligations, or warranties, and cannot be used as a legal reference. In all cases, **"Legal, to Be Referred"** below governs exclusively.

- **Use it on machines you're allowed to touch:** EasySSH is for servers, VMs, and desktops you own or have permission to manage.
- **No hacks or bypasses:** Don't abuse the Web SSH relay, rate limits, retention-request limits, or try to unlock browser-disabled Remote Desktop controls.
- **Double-check destructive actions:** Reboot, shutdown, process kill, container delete, broadcast typing, and automatic Remote Desktop setup/repair scripts act directly on your target machines.
- **Windows 10/11, Linux & Android clients only:** Older Windows OSes (such as Windows XP) are unsupported. macOS is supported as a **target VM** (via VNC), not as a native desktop client build.
- **Free open-source engines included:** EasySSH bundles or links open-source tools including FreeRDP, OpenSSL, noVNC, `webauthn-rs`, `russh`, `xterm.js`, and SSHJ under their own licenses.
- **As-is software:** EasySSH is provided free of warranties — keep your own backups of critical servers, SSH keys, and Recovery Keys.

---

## Legal, to Be Referred (Binding Terms)

### 1. License Grant & Supported Platforms
Subject to your compliance with this EULA and the Terms and Conditions (`/tnc`), Licensor grants you a limited, revocable, non-exclusive, non-transferable, royalty-free license to install and operate EasySSH on supported Windows 10/11, Linux, and Android devices you own or control (and access the Web PWA via supported browsers) strictly for lawful system administration and remote access. Legacy unsupported operating systems (including Windows XP/Vista/7/8.1) and native macOS client builds are outside the scope of support.

### 2. Authorized Use & Prohibited Conduct
You represent and warrant that you own or possess explicit written authorization to access every host, container, desktop, network, and service you connect to with EasySSH. You must not:
- Perform unauthorized access, credential stuffing, vulnerability scanning, exploitation, or denial-of-service;
- Bypass SSRF filters, authentication, rate limits (including retention-request limits), CORS/origin checks, or browser-disabled Remote Desktop protections;
- Misuse the Web SSH Relay to reach private, loopback, link-local, or cloud-metadata targets;
- Remove copyright, license, or legal attribution notices, or distribute modified binaries impersonating official EasySSH releases.

### 3. Automated Remote Desktop Setup, Destructive Operations & High-Risk Systems
EasySSH offers 1-click Remote Desktop setup/repair scripts (which may install packages, adjust group membership, modify session scripts, or restart remote services), broadcast shell input, SFTP edits/deletions, container lifecycle actions, process termination, and host reboot/shutdown commands. You assume sole responsibility for reviewing target environments (especially production hosts), maintaining independent backups, and verifying every command or automated action before execution.

### 4. Keys, Passkeys, App Lock & Account Security
You remain solely responsible for safeguarding SSH private keys, passphrases, 2FA backup codes, passkeys, and (in Zero-Knowledge mode) your 24-character Recovery Key. App Lock (biometrics/PIN/passkey) is opt-in (off by default) and relies on underlying operating-system authentication security.

### 5. Third-Party & Open-Source Software Notices
EasySSH incorporates or bundles third-party open-source components governed by their respective licenses, including:
- **FreeRDP** (Apache-2.0) — native Android RDP protocol engine (`freeRDPCore`);
- **OpenSSL** (Apache-2.0) — cryptographic TLS/crypto support linked with FreeRDP;
- **`@novnc/novnc`** (MPL-2.0) — Desktop built-in VNC/RFB canvas renderer;
- **`webauthn-rs`** (MPL-2.0) — server-side FIDO2/WebAuthn verification;
- **Rust, Tauri, React, `xterm.js`, `russh`, `russh-sftp`, `axum`, `lettre`, `@noble/hashes`, SSHJ, BouncyCastle, SQLite, Jetpack Compose, `androidx.car.app`, `androidx.biometric`, `androidx.credentials`, ZXing, and Lucide Icons** (MIT / Apache-2.0 / BSD licenses).

Upstream source and license notices remain preserved under the applicable open-source terms. Where MPL-2.0 applies to unmodified upstream packages, respective upstream rights remain intact.

### 6. Disclaimer of Warranties
TO THE MAXIMUM EXTENT PERMITTED BY APPLICABLE LAW, EASYSSH AND ALL RELATED SERVICES ARE PROVIDED **"AS IS"** AND **"AS AVAILABLE"**, WITH ALL FAULTS AND WITHOUT WARRANTY OF ANY KIND, EXPRESS, IMPLIED, OR STATUTORY, INCLUDING WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE, SECURITY, AVAILABILITY, ACCURACY, OR NON-INFRINGEMENT.

### 7. Limitation of Liability & Indemnification
TO THE MAXIMUM EXTENT PERMITTED BY APPLICABLE LAW, IN NO EVENT SHALL LICENSOR BE LIABLE FOR ANY INDIRECT, INCIDENTAL, SPECIAL, CONSEQUENTIAL, EXEMPLARY, OR PUNITIVE DAMAGES, NOR FOR ANY LOSS OF DATA, PROFITS, REVENUE, BUSINESS INTERRUPTION, SERVER DOWNTIME, FAILED UPDATES, OR UNAUTHORIZED ACCESS ARISING OUT OF OR RELATED TO YOUR USE OF OR INABILITY TO USE EASYSSH, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGES. To the maximum extent permitted by law, you agree to indemnify and hold harmless Licensor from claims, losses, or expenses arising from your unauthorized access to third-party systems or breach of this EULA.

### 8. Governing Law, Severability & Termination
This EULA is governed by the laws of **India**, with exclusive jurisdiction in the courts of **Jammu, Jammu & Kashmir, India**, without limiting mandatory consumer rights under applicable local law. If any clause is held unenforceable, the remaining clauses continue in full force. This license terminates immediately upon breach; you may terminate anytime by uninstalling EasySSH and requesting account deletion at `https://easyssh.pranavakshit.in/account/delete`.
