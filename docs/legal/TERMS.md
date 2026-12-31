# EasySSH Terms and Conditions

**Effective Date:** December 31, 2026  
**Legal Version:** `2026-12-31.1`  
**Product Version:** `2.0.1`  
**Web App:** `https://easyssh.pranavakshit.in`  
**API Endpoint:** `https://api.pranavakshit.in/easyssh`  
**Operator:** Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India  
**Contact:** `pranav@pranavakshit.in` / `support@pranavakshit.in`

---

## In Simple Words (Non-Binding Summary)

> **Important Notice:** This "In Simple Words" section is a plain-English summary for readability only. It is **not** a legal contract, creates **no** binding rights, obligations, or warranties, and cannot be used as a legal reference. In all cases, **"Legal, to Be Referred"** below governs exclusively.

- **Free best-effort service:** EasySSH runs on self-hosted infrastructure with no paid uptime guarantee (SLA).
- **Web auto-logout & idle disconnect:** Browser sessions log out automatically after **5 minutes** of inactivity. You can optionally set SSH/RDP/VNC idle auto-disconnect (`5 min`–`8 hours` or `Never`).
- **Remote Desktop limits:** Full built-in Remote Desktop (RDP/VNC) works in our Windows, Linux, and Android apps — web browsers keep Remote Desktop disabled. Android Auto shows only read-only `Monitor` and `Containers` tabs after connecting from your phone.
- **180-day archive & inactivity rules:** Deleted items/accounts are self-recoverable for **30 days**, held in extended retention days **31–180** (restore or permanent wipe by request), and permanently deleted on day **181**. Inactive accounts auto-delete after your chosen interval (**`30`–`365 days`**, default `365 days`). Switching to or from **`Never delete`** requires approval (max **5 requests per 30 minutes**).
- **When terms update:** You'll see an in-app popup summarizing changes so you can acknowledge before continuing to sync.

---

## Legal, to Be Referred (Binding Terms)

### 1. Acceptance & Updates
By accessing `https://easyssh.pranavakshit.in`, calling `https://api.pranavakshit.in/easyssh`, or installing any EasySSH client, you agree to these Terms and Conditions (`/tnc`), the Privacy Policy (`/privacy`), and the EULA (`/eula`). When material updates occur, the service increments `LEGAL_VERSION` and clients prompt you to review and acknowledge the updated version (or sign out).

### 2. Accounts, Sessions & Security Controls
- You must supply a valid email address and maintain the confidentiality of your password, recovery keys, passkeys, and optional 2FA device.
- **Web Session Timeout:** Web browser sessions expire automatically after **5 minutes** of user inactivity.
- **Remote Idle Auto-Disconnect:** Optional client-side idle disconnection (`5`, `10`, `15`, `30`, `60`, `120`, `240`, `480` minutes, or `Never`) acts on a best-effort basis using foreground user input events and is not a substitute for server-side `sshd` `ClientAliveInterval` or OS screen locks.
- **Opt-In App Lock & Passkeys:** Biometrics/passcode unlock and FIDO2/WebAuthn passkeys are optional (off by default) and remain subject to client OS capabilities.

### 3. Web SSH Relay & Rate Limits
The Web SSH Relay (`/ws/ssh`) is limited strictly to publicly routable SSH hosts you are authorized to access. Loopback, RFC 1918 private, link-local, and metadata endpoints are blocked by SSRF policy. Automated abuse, scraping, origin spoofing, or attempts to circumvent rate limits may result in temporary throttling or permanent account suspension without prior notice.

### 4. Platform Availability & No SLA
EasySSH is provided on a best-effort, "AS IS" basis without any guaranteed uptime, delivery SLA, or promise of perpetual operation. Maintenance, security patches, upstream API/OS changes, or force majeure events (including power, ISP, or cloud-provider outages) may interrupt sync, relay, email, or update availability. Operator may modify, suspend, or discontinue features at any time.

### 5. Retention, Deletion & Exemption Approvals
- **Days 0–30:** Deleted vault items remain self-recoverable in Recycle Bin; scheduled account deletions remain self-cancelable via sign-in (`POST /v1/account/cancel-deletion`).
- **Days 31–180:** Direct self-service cancellation locks. Users may submit a tracked request to **Restore** or **Permanently Wipe** archived data. Approval is at Operator's sole discretion where permitted by law.
- **Day 181+:** Live account rows and archived vault items are permanently purged automatically; disaster-recovery backups rotate out within **14 days** thereafter.
- **Inactive Account Auto-Deletion:** Non-scheduled accounts default to **365 days** of inactivity (`last_activity_at`). Standard users may select **`30`, `60`, `90`, `180`, or `365 days`**. Requesting **`Never delete`** — and requesting to switch back from **`Never delete`** to an auto-deletion interval — both require Operator approval, capped at **5 retention requests per account per rolling 30 minutes**.

### 6. Intellectual Property & Disclaimers
The EasySSH name, visual design, and original source code remain the property of Pranav Akshit and respective upstream open-source contributors. **TO THE MAXIMUM EXTENT PERMITTED BY LAW, OPERATOR DISCLAIMS ALL WARRANTIES AND SHALL NOT BE LIABLE FOR INDIRECT, INCIDENTAL, SPECIAL, CONSEQUENTIAL, OR PUNITIVE DAMAGES, DATA LOSS, OR DOWNTIME**, and nothing in these Terms excludes rights that cannot legally be waived.

### 7. Governing Law & Contact
These Terms are governed by the laws of **India**, with exclusive venue in the courts of **Jammu, Jammu & Kashmir, India**. Formal notices or grievances: `pranav@pranavakshit.in` / `support@pranavakshit.in`.
