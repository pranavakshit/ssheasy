pub const LEGAL_VERSION: &str = "2026-12-31.1";
pub const LEGAL_UPDATED_AT: &str = "2026-12-31T00:00:00Z";
pub const LEGAL_SUMMARY_BULLETS: &[&str] = &[
    "Updated retention to 180 days: Days 0–30 remain self-service recoverable; Days 31–180 allow tracked restore or permanent wipe requests; Day 181 permanently deletes data.",
    "Added configurable inactive account auto-deletion (30, 60, 90, 180, or 365 days default). Switching to Never delete — or back to auto-delete — requires approval (max 5 requests / 30 min).",
    "Added mandatory 5-minute Web session auto-logout and optional SSH/RDP/VNC idle auto-disconnect (5 min–8 hours or Never).",
    "Added opt-in App Lock (off by default), public-key-only FIDO2/WebAuthn Passkeys, opt-in RDP microphone & SAF folder sharing/syncing, and open-source notices for FreeRDP, OpenSSL, noVNC, and webauthn-rs.",
    "Added a non-binding 'In Simple Words' summary above the binding 'Legal, to Be Referred' terms.",
];

const PRIVACY_MD: &str = include_str!("../../docs/legal/PRIVACY.md");
const EULA_MD: &str = include_str!("../../docs/legal/EULA.md");
const TERMS_MD: &str = include_str!("../../docs/legal/TERMS.md");

fn escape_html(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
}

fn md_to_html(md: &str) -> String {
    let mut out = String::new();
    let mut in_ul = false;
    for raw in md.lines() {
        let line = raw.trim_end();
        if line.is_empty() {
            if in_ul {
                out.push_str("</ul>\n");
                in_ul = false;
            }
            continue;
        }
        if let Some(rest) = line.strip_prefix("# ") {
            if in_ul { out.push_str("</ul>"); in_ul = false; }
            out.push_str(&format!("<h1>{}</h1>\n", escape_html(rest)));
        } else if let Some(rest) = line.strip_prefix("## ") {
            if in_ul { out.push_str("</ul>"); in_ul = false; }
            out.push_str(&format!("<h2>{}</h2>\n", escape_html(rest)));
        } else if let Some(rest) = line.strip_prefix("> ") {
            if in_ul { out.push_str("</ul>"); in_ul = false; }
            out.push_str(&format!("<blockquote>{}</blockquote>\n", format_inline(rest)));
        } else if let Some(rest) = line.strip_prefix("- ").or_else(|| line.strip_prefix("* ")) {
            if !in_ul { out.push_str("<ul>\n"); in_ul = true; }
            out.push_str(&format!("<li>{}</li>\n", format_inline(rest)));
        } else {
            if in_ul { out.push_str("</ul>"); in_ul = false; }
            out.push_str(&format!("<p>{}</p>\n", format_inline(line)));
        }
    }
    if in_ul {
        out.push_str("</ul>\n");
    }
    out
}

fn format_inline(s: &str) -> String {
    let escaped = escape_html(s);
    // Lightweight inline **bold** and `code` formatting
    let mut out = String::new();
    let mut chars = escaped.chars().peekable();
    while let Some(ch) = chars.next() {
        if ch == '`' {
            let mut code = String::new();
            while let Some(c) = chars.next() {
                if c == '`' { break; }
                code.push(c);
            }
            out.push_str(&format!("<code>{code}</code>"));
        } else if ch == '*' && chars.peek() == Some(&'*') {
            chars.next();
            let mut bold = String::new();
            while let Some(c) = chars.next() {
                if c == '*' && chars.peek() == Some(&'*') {
                    chars.next();
                    break;
                }
                bold.push(c);
            }
            out.push_str(&format!("<strong>{bold}</strong>"));
        } else {
            out.push(ch);
        }
    }
    out
}

fn page_shell(title: &str, body: &str) -> String {
    format!(
        r#"<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<meta name="color-scheme" content="light dark" />
<title>{title} — EasySSH</title>
<style>
:root {{ color-scheme: light dark; font-family: system-ui, -apple-system, 'Segoe UI', sans-serif; line-height: 1.6; }}
body {{ margin: 0; padding: 32px 20px; background: light-dark(#f6f8fa, #0d1117); color: light-dark(#1f2328, #e6edf3); }}
main {{ max-width: 820px; margin: 0 auto; background: light-dark(#fff, #161b22); border: 1px solid light-dark(#d0d7de, #30363d); border-radius: 12px; padding: 28px 34px; }}
nav {{ margin-bottom: 18px; display: flex; gap: 14px; flex-wrap: wrap; font-size: 13px; }}
nav a {{ color: light-dark(#0969da, #2f81f7); text-decoration: none; font-weight: 600; }}
h1 {{ margin-top: 0; font-size: 24px; }}
h2 {{ margin-top: 26px; font-size: 17px; border-bottom: 1px solid light-dark(#e1e6ec, #21262d); padding-bottom: 4px; }}
code {{ font-family: ui-monospace, Menlo, Consolas, monospace; font-size: 0.9em; background: light-dark(#eaeef2, #21262d); padding: 1px 5px; border-radius: 4px; }}
blockquote {{ margin: 14px 0; padding: 10px 14px; border-left: 3px solid light-dark(#9a6700, #d29922); background: light-dark(#fff8c5, rgba(210,153,34,0.12)); border-radius: 0 6px 6px 0; }}
button {{ background: #cf222e; color: #fff; border: none; border-radius: 6px; padding: 10px 16px; font-weight: 600; cursor: pointer; }}
</style>
</head>
<body>
<main>
<nav>
<a href="/">← EasySSH App</a>
<a href="/privacy">Privacy Policy</a>
<a href="/eula">EULA</a>
<a href="/tnc">Terms &amp; Conditions</a>
<a href="/account/delete">Delete Account</a>
</nav>
{body}
</main>
</body>
</html>"#
    )
}

pub fn privacy_html() -> String {
    page_shell("Privacy Policy", &md_to_html(PRIVACY_MD))
}

pub fn eula_html() -> String {
    page_shell("EULA", &md_to_html(EULA_MD))
}

pub fn terms_html() -> String {
    page_shell("Terms & Conditions", &md_to_html(TERMS_MD))
}

pub fn delete_account_html() -> String {
    page_shell(
        "Delete Account & Data",
        r#"<h1>Delete Your EasySSH Account &amp; Data</h1>
<p><strong>In Simple Words (Non-Binding Summary):</strong> You can delete your cloud account anytime. For the first 30 days you can cancel the deletion yourself. From day 31 to day 180 you can request restoration or permanent wipe. On day 181 everything live is permanently erased. The formal terms in <code>/tnc</code> and <code>/privacy</code> govern legally.</p>
<ul>
<li><strong>Days 0–30 (Self-Service Cancel):</strong> Sign in at <a href="/">EasySSH Web</a>, Windows, Linux, or Android, open <strong>Account &amp; Sync</strong>, and request deletion. Sessions pause immediately, and signing back in within 30 days lets you click <strong>Cancel Deletion &amp; Restore Account</strong> directly.</li>
<li><strong>Days 31–180 (Extended Retention Hold):</strong> Self-service cancellation locks. Sign in to view the remaining countdown and submit a tracked <strong>Request Restoration</strong> or <strong>Request Permanent Wipe</strong> request (max 5 requests per 30 minutes).</li>
<li><strong>Day 181+ (Permanent Erasure):</strong> An automated database transaction permanently deletes every live row tied to your account.</li>
<li><strong>Inactive accounts:</strong> Accounts not scheduled for deletion expire automatically after your configured inactivity interval (<code>30</code>, <code>60</code>, <code>90</code>, <code>180</code>, or <code>365</code> days default). <code>Never delete</code> requires administrator approval.</li>
<li><strong>Direct API / Email:</strong> Authenticated clients call <code>DELETE /v1/account</code>, or email <code>support@pranavakshit.in</code> from your registered address.</li>
</ul>
<blockquote>Once permanently deleted on day 181, 100% of live server-side data is removed and unrecoverable (prior compressed disaster-recovery database backups age out automatically within 14 days). Local offline profiles and keys stay on your devices until you clear app data or uninstall.</blockquote>"#,
    )
}
