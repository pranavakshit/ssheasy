# EasySSH Terms and Conditions

**Effective Date:** December 24, 2026  
**Version:** 1.1.1  
**Service URL:** `https://easyssh.pranavakshit.in`  
**Operator:** Pranav Akshit (Individual Developer), Jammu, Jammu & Kashmir, India  
**Contact:** `pranav@pranavakshit.in`

## 1. Acceptance of Terms
By accessing `https://easyssh.pranavakshit.in` or using the EasySSH Desktop or Android applications, you agree to these Terms and Conditions (`/tnc`), the Privacy Policy (`/privacy`), and the End-User License Agreement (`/eula`).

## 2. Accounts & Security
- You must provide a valid email address and keep your credentials and optional 2FA authenticator secure.
- You are responsible for all activity occurring under your account.
- You may enable or disable optional RFC 6238 TOTP 2FA and switch between **Easy Recovery** and **Zero-Knowledge** modes at any time.

## 3. Web SSH Relay Rules
The Web SSH Relay at `/ws/ssh` is provided exclusively to enable browser-based SSH/SFTP/Ops access to **publicly routable SSH hosts you are authorized to access**. Private/loopback/link-local targets are intentionally blocked by SSRF policy. Automated abuse, SSRF attempts, bypassing origin protections, or overloading relay resources may result in immediate rate-limiting or account suspension.

## 4. Availability & No SLA
EasySSH is provided on a best-effort basis on self-hosted Oracle Cloud infrastructure with no guaranteed uptime SLA. Scheduled maintenance or emergency security patching may temporarily interrupt sync, email reset delivery, or relay availability.

## 5. Account & Data Deletion
You may request permanent deletion of your cloud vault or full account at any time inside the app or via `https://easyssh.pranavakshit.in/account/delete`. Account deletion enters a **30-day recoverable grace period** (cancelable anytime by signing in and choosing **Cancel Deletion & Restore Account**) after which all live cloud data is permanently erased; disaster-recovery database snapshots rotate out within 14 days thereafter. Deleted Hosts and SSH Keys stay in the Recycle Bin for 30 days before automatic purge.

## 6. Intellectual Property
The EasySSH name, logo, UI design, and original source code remain the property of Pranav Akshit and respective upstream contributors as licensed under the repository `LICENSE` file.

## 7. Governing Law & Dispute Resolution
These Terms are governed by the laws of **India**, subject to the exclusive jurisdiction of the courts located in **Jammu, Jammu & Kashmir, India**, without waiving mandatory consumer protection rights under your local law.

## 8. Contact
Questions, grievance redressal, or legal notices: `pranav@pranavakshit.in`.
