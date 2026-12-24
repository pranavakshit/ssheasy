import React, { useEffect, useState } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  Download,
  Eye,
  EyeOff,
  KeyRound,
  LogOut,
  Shield,
  ShieldAlert,
  Trash2,
  Upload,
} from 'lucide-react';
import { Modal } from '../components/Modal';
import type { AppPreferences, RecoveryMode } from '../platform/types';

interface AccountUser {
  id: string;
  email: string;
  recoveryMode: RecoveryMode;
  totpEnabled: boolean;
}

interface AccountViewProps {
  prefs: AppPreferences;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

const AUTH_CHANNEL = 'easyssh_auth';

export function AccountView({ prefs, onToast }: AccountViewProps) {
  const apiBase = prefs.syncServerUrl.replace(/\/+$/, '');
  const [authTab, setAuthTab] = useState<'login' | 'register' | 'forgot'>('login');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [showPass, setShowPass] = useState(false);
  const [regMode, setRegMode] = useState<RecoveryMode>('easy_recovery');
  const [busy, setBusy] = useState(false);

  // In-memory-only access token (NEVER written to localStorage/IndexedDB!)
  const [accessToken, setAccessToken] = useState<string | null>(null);
  const [user, setUser] = useState<AccountUser | null>(null);
  const [challengeId, setChallengeId] = useState<string | null>(null);
  const [otpCode, setOtpCode] = useState('');

  // 2FA setup modal
  const [totpSecret, setTotpSecret] = useState<string | null>(null);
  const [otpauthUrl, setOtpauthUrl] = useState<string | null>(null);
  const [totpConfirm, setTotpConfirm] = useState('');
  const [backupCodes, setBackupCodes] = useState<string[] | null>(null);

  // Recovery mode switch modal
  const [switchTarget, setSwitchTarget] = useState<RecoveryMode | null>(null);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [deleteEmailConfirm, setDeleteEmailConfirm] = useState('');

  // Cross-tab logout sync via BroadcastChannel
  useEffect(() => {
    if (typeof BroadcastChannel === 'undefined') return;
    const ch = new BroadcastChannel(AUTH_CHANNEL);
    ch.onmessage = (ev) => {
      if (ev.data === 'logout') {
        setAccessToken(null);
        setUser(null);
      }
    };
    return () => ch.close();
  }, []);

  const authHeaders = (): HeadersInit => ({
    'Content-Type': 'application/json',
    'X-EasySSH-Client': 'easyssh-ui/1.0',
    ...(accessToken ? { Authorization: `Bearer ${accessToken}` } : {}),
  });

  const handleLogin = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try {
      const resp = await fetch(`${apiBase}/v1/auth/login`, {
        method: 'POST',
        headers: authHeaders(),
        credentials: 'include',
        body: JSON.stringify({ email, password, deviceLabel: navigator.userAgent.slice(0, 60) }),
      });
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Sign in failed');
      if (data.requires2fa) {
        setChallengeId(data.challengeId);
        onToast('Enter your 6-digit authenticator code or backup code.', 'info');
      } else {
        setAccessToken(data.accessToken);
        setUser(data.user);
        setPassword('');
        onToast('Signed in to EasySSH Sync.', 'success');
      }
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleVerify2fa = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!challengeId) return;
    setBusy(true);
    try {
      const resp = await fetch(`${apiBase}/v1/auth/login/2fa`, {
        method: 'POST',
        headers: authHeaders(),
        credentials: 'include',
        body: JSON.stringify({ challengeId, code: otpCode, deviceLabel: navigator.userAgent.slice(0, 60) }),
      });
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || '2FA verification failed');
      setAccessToken(data.accessToken);
      setUser(data.user);
      setChallengeId(null);
      setOtpCode('');
      setPassword('');
      onToast('2FA verified — signed in.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleRegister = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try {
      const resp = await fetch(`${apiBase}/v1/auth/register`, {
        method: 'POST',
        headers: authHeaders(),
        credentials: 'include',
        body: JSON.stringify({ email, password, recoveryMode: regMode, deviceLabel: navigator.userAgent.slice(0, 60) }),
      });
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Registration failed');
      setAccessToken(data.accessToken);
      setUser(data.user);
      setPassword('');
      onToast('Account created.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleForgot = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try {
      const resp = await fetch(`${apiBase}/v1/auth/forgot-password`, {
        method: 'POST',
        headers: authHeaders(),
        body: JSON.stringify({ email }),
      });
      const data = await resp.json();
      onToast(data.message || 'Reset request queued.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleLogout = async () => {
    await fetch(`${apiBase}/v1/auth/logout`, { method: 'POST', credentials: 'include' }).catch(() => {});
    setAccessToken(null);
    setUser(null);
    if (typeof BroadcastChannel !== 'undefined') {
      new BroadcastChannel(AUTH_CHANNEL).postMessage('logout');
    }
    onToast('Signed out.', 'info');
  };

  const handleStart2faSetup = async () => {
    const resp = await fetch(`${apiBase}/v1/auth/2fa/setup`, { method: 'POST', headers: authHeaders() });
    const data = await resp.json();
    if (!resp.ok) {
      onToast(data.error || 'Setup failed', 'error');
      return;
    }
    setTotpSecret(data.secret);
    setOtpauthUrl(data.otpauthUrl);
    setTotpConfirm('');
  };

  const handleEnable2fa = async (e: React.FormEvent) => {
    e.preventDefault();
    const resp = await fetch(`${apiBase}/v1/auth/2fa/enable`, {
      method: 'POST',
      headers: authHeaders(),
      body: JSON.stringify({ code: totpConfirm }),
    });
    const data = await resp.json();
    if (!resp.ok) {
      onToast(data.error || 'Invalid code', 'error');
      return;
    }
    setBackupCodes(data.backupCodes);
    setTotpSecret(null);
    setOtpauthUrl(null);
    setUser((u) => (u ? { ...u, totpEnabled: true } : u));
    onToast('2FA enabled! Save your 8 single-use backup codes.', 'success');
  };

  const handleSwitchMode = async () => {
    if (!switchTarget || !user) return;
    const resp = await fetch(`${apiBase}/v1/vault/recovery-mode`, {
      method: 'PUT',
      headers: authHeaders(),
      body: JSON.stringify({ targetMode: switchTarget, pruneSnapshots: false }),
    });
    const data = await resp.json();
    if (!resp.ok) {
      onToast(data.error || 'Mode switch failed', 'error');
      return;
    }
    setUser({ ...user, recoveryMode: switchTarget });
    setSwitchTarget(null);
    onToast(
      switchTarget === 'zero_knowledge'
        ? 'Switched to Zero-Knowledge mode — server recovery DEK wiped atomically.'
        : 'Switched to Easy Recovery mode.',
      'success',
    );
  };

  const handleExport = async () => {
    const resp = await fetch(`${apiBase}/v1/account/export`, { headers: authHeaders() });
    const data = await resp.json();
    if (!resp.ok) {
      onToast(data.error || 'Export failed', 'error');
      return;
    }
    const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `easyssh-account-export-${Date.now()}.json`;
    a.click();
    URL.revokeObjectURL(url);
    onToast('Downloaded account export JSON.', 'success');
  };

  const handleHardDelete = async () => {
    const resp = await fetch(`${apiBase}/v1/account`, {
      method: 'DELETE',
      headers: authHeaders(),
      credentials: 'include',
    });
    if (!resp.ok) {
      const data = await resp.json().catch(() => ({}));
      onToast(data.error || 'Delete failed', 'error');
      return;
    }
    setAccessToken(null);
    setUser(null);
    setDeleteOpen(false);
    setDeleteEmailConfirm('');
    onToast('Account and all cloud data permanently deleted.', 'success');
  };

  if (user && accessToken) {
    return (
      <div className="page-scroll">
        <div className="page-header">
          <div>
            <h1 className="page-title">Account &amp; Sync</h1>
            <p className="page-subtitle">Signed in as {user.email}</p>
          </div>
          <button type="button" className="btn" onClick={handleLogout}>
            <LogOut size={14} /> Sign Out
          </button>
        </div>

        <div className="settings-stack">
          <section className="settings-section">
            <h2><Shield size={15} style={{ verticalAlign: -2, marginRight: 6 }} />Encryption &amp; Recovery Mode</h2>
            <div className="settings-row">
              <div>
                <strong>
                  Current Mode:{' '}
                  <span className={`badge ${user.recoveryMode === 'zero_knowledge' ? 'badge-dev' : 'badge-staging'}`}>
                    {user.recoveryMode === 'zero_knowledge' ? 'Zero-Knowledge' : 'Easy Recovery'}
                  </span>
                </strong>
                <div style={{ fontSize: 12, color: 'var(--text-secondary)', marginTop: 4 }}>
                  {user.recoveryMode === 'zero_knowledge'
                    ? 'Server recovery DEK is wiped. Only your password or Recovery Key can decrypt cloud backups.'
                    : 'Password reset preserves cloud backups via an isolated server recovery key (chmod 400). Switch anytime.'}
                </div>
              </div>
              <button
                type="button"
                className="btn btn-sm"
                onClick={() => setSwitchTarget(user.recoveryMode === 'zero_knowledge' ? 'easy_recovery' : 'zero_knowledge')}
              >
                Switch to {user.recoveryMode === 'zero_knowledge' ? 'Easy Recovery' : 'Zero-Knowledge'}
              </button>
            </div>
          </section>

          <section className="settings-section">
            <h2><KeyRound size={15} style={{ verticalAlign: -2, marginRight: 6 }} />Two-Factor Authentication (Optional TOTP)</h2>
            <div className="settings-row">
              <div>
                <strong>Status: {user.totpEnabled ? 'Enabled (RFC 6238)' : 'Disabled'}</strong>
                <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                  6-digit rotating authenticator codes + 8 single-use hashed backup codes.
                </div>
              </div>
              {user.totpEnabled ? (
                <button
                  type="button"
                  className="btn btn-danger btn-sm"
                  onClick={async () => {
                    const resp = await fetch(`${apiBase}/v1/auth/2fa/disable`, { method: 'POST', headers: authHeaders() });
                    if (resp.ok) {
                      setUser({ ...user, totpEnabled: false });
                      onToast('2FA disabled.', 'info');
                    }
                  }}
                >
                  Disable 2FA
                </button>
              ) : (
                <button type="button" className="btn btn-primary btn-sm" onClick={handleStart2faSetup}>
                  Enable 2FA
                </button>
              )}
            </div>
          </section>

          <section className="settings-section">
            <h2>Privacy, Export &amp; Hard Delete</h2>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
              <button type="button" className="btn" onClick={handleExport}>
                <Download size={14} /> Export My Data (JSON)
              </button>
              <button
                type="button"
                className="btn btn-warning"
                onClick={async () => {
                  const r = await fetch(`${apiBase}/v1/vault`, { method: 'DELETE', headers: authHeaders() });
                  if (r.ok) onToast('Cloud vault deleted (account retained).', 'info');
                }}
              >
                Delete Cloud Vault Only
              </button>
              <button type="button" className="btn btn-danger" onClick={() => setDeleteOpen(true)}>
                <Trash2 size={14} /> Delete Account Permanently
              </button>
            </div>
          </section>
        </div>

        <Modal
          open={Boolean(totpSecret)}
          title="Set Up Authenticator 2FA"
          onClose={() => setTotpSecret(null)}
          footer={
            <>
              <button type="button" className="btn" onClick={() => setTotpSecret(null)}>Cancel</button>
              <button type="submit" form="totp-enable-form" className="btn btn-primary">Verify &amp; Enable</button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 12.5 }}>
            Add this secret to Google Authenticator, Bitwarden, Authy, or 1Password:
          </p>
          <div className="input mono" style={{ wordBreak: 'break-all' }}>{totpSecret}</div>
          {otpauthUrl && <div className="mono" style={{ fontSize: 11, color: 'var(--text-secondary)', wordBreak: 'break-all' }}>{otpauthUrl}</div>}
          <form id="totp-enable-form" onSubmit={handleEnable2fa}>
            <div className="field">
              <label htmlFor="totp-verify">6-Digit Verification Code</label>
              <input
                id="totp-verify"
                className="input mono"
                inputMode="numeric"
                autoComplete="one-time-code"
                value={totpConfirm}
                onChange={(e) => setTotpConfirm(e.target.value)}
                placeholder="123456"
                required
                autoFocus
              />
            </div>
          </form>
        </Modal>

        <Modal
          open={Boolean(backupCodes)}
          title="Save Your 8 Single-Use Backup Codes"
          onClose={() => setBackupCodes(null)}
          footer={<button type="button" className="btn btn-primary" onClick={() => setBackupCodes(null)}>I Have Saved These</button>}
        >
          <div className="alert alert-warning">
            <AlertTriangle size={16} /> These codes are shown only once and stored hashed on the server.
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, 1fr)', gap: 8 }}>
            {backupCodes?.map((c) => (
              <div key={c} className="input mono" style={{ textAlign: 'center', fontWeight: 700 }}>{c}</div>
            ))}
          </div>
        </Modal>

        <Modal
          open={Boolean(switchTarget)}
          title={`Switch to ${switchTarget === 'zero_knowledge' ? 'Zero-Knowledge' : 'Easy Recovery'}`}
          onClose={() => setSwitchTarget(null)}
          footer={
            <>
              <button type="button" className="btn" onClick={() => setSwitchTarget(null)}>Cancel</button>
              <button type="button" className="btn btn-primary" onClick={handleSwitchMode}>Confirm Switch</button>
            </>
          }
        >
          <p style={{ margin: 0 }}>
            {switchTarget === 'zero_knowledge'
              ? 'Switching to Zero-Knowledge atomically wipes the server-wrapped recovery DEK from the database. Future password resets without your Recovery Key cannot decrypt old cloud backups.'
              : 'Switching to Easy Recovery lets future email password resets preserve your backups using the isolated server recovery key.'}
          </p>
        </Modal>

        <Modal
          open={deleteOpen}
          title="Delete Account Permanently"
          onClose={() => setDeleteOpen(false)}
          footer={
            <>
              <button type="button" className="btn" autoFocus onClick={() => setDeleteOpen(false)}>Cancel</button>
              <button type="button" className="btn btn-danger" disabled={deleteEmailConfirm !== user.email} onClick={handleHardDelete}>
                Permanently Delete
              </button>
            </>
          }
        >
          <div className="alert alert-danger">
            <ShieldAlert size={16} /> Transactionally deletes your account, vault, snapshots, devices, and 2FA codes. Cannot be undone.
          </div>
          <div className="field">
            <label htmlFor="del-email">Type <code>{user.email}</code> to confirm</label>
            <input id="del-email" className="input" value={deleteEmailConfirm} onChange={(e) => setDeleteEmailConfirm(e.target.value)} />
          </div>
        </Modal>
      </div>
    );
  }

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title">Account &amp; Encrypted Sync</h1>
          <p className="page-subtitle">
            Optional self-hosted sync on <code>{apiBase}</code>. Signed-out apps make zero outbound calls.
          </p>
        </div>
      </div>

      <div className="settings-stack" style={{ maxWidth: 480 }}>
        {challengeId ? (
          <section className="settings-section">
            <h2>Two-Factor Challenge</h2>
            <form onSubmit={handleVerify2fa} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div className="field">
                <label htmlFor="otp-in">6-Digit Code or Backup Code</label>
                <input
                  id="otp-in"
                  name="otp"
                  className="input mono"
                  inputMode="numeric"
                  autoComplete="one-time-code"
                  value={otpCode}
                  onChange={(e) => setOtpCode(e.target.value)}
                  required
                  autoFocus
                />
              </div>
              <button type="submit" className="btn btn-primary" disabled={busy}>Verify &amp; Sign In</button>
              <button type="button" className="btn btn-ghost" onClick={() => setChallengeId(null)}>Back</button>
            </form>
          </section>
        ) : (
          <section className="settings-section">
            <div className="segmented" style={{ alignSelf: 'flex-start' }}>
              <button type="button" className={authTab === 'login' ? 'active' : ''} onClick={() => setAuthTab('login')}>Sign In</button>
              <button type="button" className={authTab === 'register' ? 'active' : ''} onClick={() => setAuthTab('register')}>Create Account</button>
              <button type="button" className={authTab === 'forgot' ? 'active' : ''} onClick={() => setAuthTab('forgot')}>Forgot</button>
            </div>

            {authTab === 'login' && (
              <form onSubmit={handleLogin} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                <div className="field">
                  <label htmlFor="login-email">Email</label>
                  <input
                    id="login-email"
                    name="email"
                    type="email"
                    className="input"
                    autoComplete="username"
                    spellCheck={false}
                    value={email}
                    onChange={(e) => setEmail(e.target.value)}
                    required
                  />
                </div>
                <div className="field">
                  <label htmlFor="login-password">Password</label>
                  <div className="input-with-btn">
                    <input
                      id="login-password"
                      name="password"
                      type={showPass ? 'text' : 'password'}
                      className="input"
                      autoComplete="current-password"
                      value={password}
                      onChange={(e) => setPassword(e.target.value)}
                      required
                    />
                    <button type="button" className="btn btn-icon" aria-label="Show password" onClick={() => setShowPass((v) => !v)}>
                      {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
                    </button>
                  </div>
                </div>
                <button type="submit" className="btn btn-primary" disabled={busy}>Sign In</button>
              </form>
            )}

            {authTab === 'register' && (
              <form onSubmit={handleRegister} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                <div className="field">
                  <label htmlFor="reg-email">Email</label>
                  <input
                    id="reg-email"
                    name="email"
                    type="email"
                    className="input"
                    autoComplete="username"
                    spellCheck={false}
                    value={email}
                    onChange={(e) => setEmail(e.target.value)}
                    required
                  />
                </div>
                <div className="field">
                  <label htmlFor="reg-password">New Password (10+ chars)</label>
                  <div className="input-with-btn">
                    <input
                      id="reg-password"
                      name="new-password"
                      type={showPass ? 'text' : 'password'}
                      className="input"
                      autoComplete="new-password"
                      minLength={10}
                      value={password}
                      onChange={(e) => setPassword(e.target.value)}
                      required
                    />
                    <button type="button" className="btn btn-icon" aria-label="Show password" onClick={() => setShowPass((v) => !v)}>
                      {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
                    </button>
                  </div>
                </div>
                <div className="field">
                  <label>Encryption &amp; Recovery Mode</label>
                  <div className="segmented">
                    <button type="button" className={regMode === 'easy_recovery' ? 'active' : ''} onClick={() => setRegMode('easy_recovery')}>
                      Easy Recovery (Default)
                    </button>
                    <button type="button" className={regMode === 'zero_knowledge' ? 'active' : ''} onClick={() => setRegMode('zero_knowledge')}>
                      Zero-Knowledge
                    </button>
                  </div>
                </div>
                {regMode === 'easy_recovery' ? (
                  <div className="alert alert-warning">
                    <AlertTriangle size={16} style={{ flexShrink: 0 }} />
                    <span>
                      <strong>Upfront Notice:</strong> Easy Recovery wraps your vault DEK with an isolated server
                      recovery key so password resets keep 100% of backups. You can switch to strict Zero-Knowledge
                      anytime.
                    </span>
                  </div>
                ) : (
                  <div className="alert alert-success">
                    <CheckCircle2 size={16} style={{ flexShrink: 0 }} />
                    <span>Zero-Knowledge stores zero recovery keys on the server. Save your Recovery Key safely!</span>
                  </div>
                )}
                <button type="submit" className="btn btn-primary" disabled={busy}>Create Account</button>
              </form>
            )}

            {authTab === 'forgot' && (
              <form onSubmit={handleForgot} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                <div className="field">
                  <label htmlFor="fp-email">Registered Email</label>
                  <input id="fp-email" type="email" className="input" autoComplete="username" value={email} onChange={(e) => setEmail(e.target.value)} required />
                </div>
                <button type="submit" className="btn btn-primary" disabled={busy}>Request Reset</button>
              </form>
            )}

            <div style={{ fontSize: 11.5, color: 'var(--text-secondary)', display: 'flex', gap: 10, flexWrap: 'wrap' }}>
              <a href="/privacy" style={{ color: 'var(--accent)' }}>Privacy Policy</a>
              <a href="/eula" style={{ color: 'var(--accent)' }}>EULA</a>
              <a href="/tnc" style={{ color: 'var(--accent)' }}>Terms</a>
              <a href="/account/delete" style={{ color: 'var(--accent)' }}>Deletion Info</a>
            </div>
          </section>
        )}

        <section className="settings-section">
          <h2><Upload size={14} style={{ verticalAlign: -2, marginRight: 6 }} />Offline Backup (.easyssh)</h2>
          <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)' }}>
            Encrypted backup files stay strictly under your control.
          </p>
        </section>
      </div>
    </div>
  );
}
