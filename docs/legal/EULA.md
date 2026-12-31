# EasySSH End-User License Agreement (EULA)

**Effective Date:** December 24, 2026  
**Version:** 1.1.1  
**Product:** EasySSH (Windows Desktop, Web App, and Android App)  
**Licensor:** Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India  
**Support Contact:** `pranav@pranavakshit.in`

## 1. Grant of License
Subject to your compliance with this EULA and the Terms and Conditions (`/tnc`), Licensor grants you a revocable, non-exclusive, non-transferable, royalty-free license to install and use EasySSH on devices you own or control for lawful system administration and remote access.

## 2. Acceptable & Authorized Use Only
You may use EasySSH **solely** to connect to, inspect, transfer files with, or administer servers, networks, and containers that you **own or have explicit written authorization to access**. Unauthorized access, credential stuffing, scanning, denial-of-service, or exploitation is strictly prohibited.

## 3. Restrictions
Except where permitted by applicable open-source licenses or mandatory law, you may not:
- Circumvent security checks, SSRF policies, authentication, or rate limits on `https://easyssh.pranavakshit.in`;
- Use the Web SSH Relay to pivot into third-party internal networks, cloud metadata endpoints, or unlawful targets;
- Redistribute modified binaries impersonating EasySSH or stripping attribution/legal notices.

## 4. Keys, Backups & Recovery Mode
You are solely responsible for securing your SSH private keys, passphrases, 2FA backup codes, and (in Zero-Knowledge mode) your 24-character Recovery Key. Licensor cannot recover Zero-Knowledge vaults if both password and Recovery Key are lost.

## 5. High-Risk & Production Systems Warning
EasySSH provides powerful operations features including shell broadcast input, SFTP editing/deletion, container removal, process killing, `xrdp` package installation previews, and server reboot/shutdown. You assume full responsibility for verifying targets (including `PROD`-tagged hosts) and maintaining independent server backups before running destructive actions.

## 6. Third-Party Software & Open-Source Attribution
EasySSH incorporates open-source components including Rust, Tauri, React, `xterm.js`, `russh`, `russh-sftp`, `axum`, `lettre`, `@noble/hashes`, SSHJ, BouncyCastle, SQLite, Jetpack Compose, `androidx.car.app`, and Lucide Icons under their respective open-source licenses (MIT, Apache-2.0, BSD, etc.). Upstream repository attribution is preserved in the repository `LICENSE` file.

## 7. Disclaimer of Warranties & Limitation of Liability
TO THE MAXIMUM EXTENT PERMITTED BY LAW, EASYSSH IS PROVIDED **"AS IS"** AND **"AS AVAILABLE"** WITHOUT WARRANTIES OF ANY KIND, EXPRESS OR IMPLIED. IN NO EVENT SHALL LICENSOR BE LIABLE FOR INDIRECT, INCIDENTAL, SPECIAL, CONSEQUENTIAL, OR PUNITIVE DAMAGES, DATA LOSS, SERVER DOWNTIME, OR UNAUTHORIZED ACCESS ARISING FROM YOUR USE OF THE SOFTWARE.

## 8. Governing Law & Termination
This EULA is governed by the laws of **India**, with exclusive venue in the courts of **Jammu, Jammu & Kashmir, India**, without waiving mandatory consumer protection rights under your local law. This license terminates automatically if you breach this EULA; you may terminate anytime by uninstalling EasySSH and deleting your account at `https://easyssh.pranavakshit.in/account/delete`.
