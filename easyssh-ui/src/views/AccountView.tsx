import React, { useEffect, useRef, useState } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  CloudDownload,
  CloudUpload,
  Copy,
  Download,
  Eye,
  EyeOff,
  KeyRound,
  LogOut,
  RefreshCw,
  Shield,
  ShieldAlert,
  Trash2,
  Upload,
} from 'lucide-react';
import { QRCodeSVG } from 'qrcode.react';
import { Modal } from '../components/Modal';
import { SkeletonBox, SkeletonRegion } from '../components/Skeleton';
import {
  apiFetch,
  buildApiBase,
  clearAuthState,
  clearNativeAuthTokens,
  getAuthState,
  getDesktopRefreshToken,
  getDesktopTrusted2faToken,
  persistNativeAuthTokens,
  setAuthState,
  subscribeAuth,
  tryRefreshSession,
  updateAuthUser,
  type AuthState,
} from '../platform/authStore';
import {
  clearSyncOnSignOut,
  getSyncState,
  rememberSyncPassword,
  subscribeSync,
  syncNow,
  type SyncStateSnapshot,
} from '../platform/syncEngine';
import { getTransport } from '../platform/transport';
import type { AppPreferences, RecoveryMode } from '../platform/types';

interface AccountViewProps {
  prefs: AppPreferences;
  recycleCount?: number;
  onOpenRecycleBin?: () => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
  onVaultRestored?: () => void;
  fullScreenGate?: boolean;
  onAuthenticated?: () => void;
  onContinueOffline?: () => void;
}

export function AccountView({
  prefs,
  recycleCount = 0,
  onOpenRecycleBin,
  onToast,
  onVaultRestored,
  fullScreenGate = false,
  onAuthenticated,
  onContinueOffline,
}: AccountViewProps) {
  const transport = getTransport();
  const apiBase = buildApiBase(prefs.syncServerUrl);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const [auth, setAuth] = useState<AuthState>(() => getAuthState());
  const [authTab, setAuthTab] = useState<'login' | 'register' | 'forgot' | 'reset'>(() => {
    if (typeof window !== 'undefined' && new URLSearchParams(window.location.search).get('reset')) {
      return 'reset';
    }
    return 'login';
  });
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [resetToken, setResetToken] = useState(() => {
    if (typeof window !== 'undefined') {
      return new URLSearchParams(window.location.search).get('reset') ?? '';
    }
    return '';
  });
  const [newPassword, setNewPassword] = useState('');
  const [showPass, setShowPass] = useState(false);
  const [regMode, setRegMode] = useState<RecoveryMode>('easy_recovery');
  const [busy, setBusy] = useState(false);

  const [challengeId, setChallengeId] = useState<string | null>(null);
  const [otpCode, setOtpCode] = useState('');
  const [trustDevice30Days, setTrustDevice30Days] = useState(true);

  // Cloud vault state
  const [syncState, setSyncState] = useState<SyncStateSnapshot>(() => getSyncState());
  const [vaultVersion, setVaultVersion] = useState<number>(0);
  const [vaultMetaLoading, setVaultMetaLoading] = useState<boolean>(false);
  const [vaultPass, setVaultPass] = useState('');
  const [snapshotCount, setSnapshotCount] = useState<number>(0);
  const [recoveryKeyModal, setRecoveryKeyModal] = useState<string | null>(null);

  // Offline .easyssh backup state
  const [backupPass, setBackupPass] = useState('');

  // 2FA setup modal
  const [totpSecret, setTotpSecret] = useState<string | null>(null);
  const [otpauthUrl, setOtpauthUrl] = useState<string | null>(null);
  const [totpConfirm, setTotpConfirm] = useState('');
  const [backupCodes, setBackupCodes] = useState<string[] | null>(null);

  // Recovery mode switch modal
  const [switchTarget, setSwitchTarget] = useState<RecoveryMode | null>(null);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [deleteEmailConfirm, setDeleteEmailConfirm] = useState('');

  useEffect(() => {
    const unsubAuth = subscribeAuth(setAuth);
    const unsubSync = subscribeSync(setSyncState);
    if (!fullScreenGate && !getAuthState().accessToken && authTab !== 'reset') {
      tryRefreshSession(apiBase).catch(() => {});
    }
    return () => {
      unsubAuth();
      unsubSync();
    };
  }, [apiBase, authTab, fullScreenGate]);

  useEffect(() => {
    if (!auth.accessToken) return;
    setVaultMetaLoading(true);
    apiFetch(apiBase, '/v1/vault')
      .then((r) => (r.ok ? r.json() : null))
      .then((data) => {
        if (!data) return;
        setVaultVersion(data.vault?.version ?? 0);
        setSnapshotCount(Array.isArray(data.snapshots) ? data.snapshots.length : 0);
      })
      .catch(() => {})
      .finally(() => setVaultMetaLoading(false));
  }, [apiBase, auth.accessToken]);

  const copyWithAutoClear = async (text: string, label: string) => {
    await navigator.clipboard.writeText(text);
    const secs = Math.max(5, prefs.clipboardClearSecs || 30);
    onToast(`${label} copied — clipboard clears in ${secs}s.`, 'success');
    window.setTimeout(() => {
      navigator.clipboard.writeText('').catch(() => {});
    }, secs * 1000);
  };

  const deviceLabel = transport.isDesktop
    ? 'EasySSH Windows'
    : navigator.userAgent.slice(0, 60) || 'EasySSH Web';

  const handleLogin = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try {
      const trustedDeviceToken = transport.isDesktop ? await getDesktopTrusted2faToken() : null;
      const resp = await apiFetch(
        apiBase,
        '/v1/auth/login',
        {
          method: 'POST',
          body: JSON.stringify({
            email,
            password,
            deviceLabel,
            ...(trustedDeviceToken ? { trustedDeviceToken } : {}),
          }),
        },
        false,
      );
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Sign in failed');
      if (data.requires2fa) {
        setChallengeId(data.challengeId);
        onToast('Enter your 6-digit authenticator code or backup code.', 'info');
      } else {
        await persistNativeAuthTokens(data.refreshToken, data.trustedDeviceToken);
        await rememberSyncPassword(password);
        setAuthState({ accessToken: data.accessToken, user: data.user });
        setVaultPass(password);
        setPassword('');
        onToast('Signed in to EasySSH Sync.', 'success');
        onAuthenticated?.();
        syncNow(apiBase, 'launch').catch(() => {});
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
      const resp = await apiFetch(
        apiBase,
        '/v1/auth/login/2fa',
        {
          method: 'POST',
          body: JSON.stringify({
            challengeId,
            code: otpCode,
            deviceLabel,
            trustDevice30Days,
          }),
        },
        false,
      );
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || '2FA verification failed');
      await persistNativeAuthTokens(data.refreshToken, data.trustedDeviceToken);
      await rememberSyncPassword(password);
      setAuthState({ accessToken: data.accessToken, user: data.user });
      setChallengeId(null);
      setOtpCode('');
      setVaultPass(password);
      setPassword('');
      onToast(
        trustDevice30Days
          ? '2FA verified — this device is trusted for 30 days.'
          : '2FA verified — signed in.',
        'success',
      );
      onAuthenticated?.();
      syncNow(apiBase, 'launch').catch(() => {});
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
      const resp = await apiFetch(
        apiBase,
        '/v1/auth/register',
        {
          method: 'POST',
          body: JSON.stringify({
            email,
            password,
            recoveryMode: regMode,
            deviceLabel,
          }),
        },
        false,
      );
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Registration failed');
      await persistNativeAuthTokens(data.refreshToken, data.trustedDeviceToken);
      await rememberSyncPassword(password);
      setAuthState({ accessToken: data.accessToken, user: data.user });
      setVaultPass(password);
      setPassword('');
      onToast('Account created.', 'success');
      onAuthenticated?.();
      syncNow(apiBase, 'launch').catch(() => {});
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
      const resp = await apiFetch(
        apiBase,
        '/v1/auth/forgot-password',
        { method: 'POST', body: JSON.stringify({ email }) },
        false,
      );
      const data = await resp.json();
      onToast(data.message || 'If an account exists, reset instructions have been sent.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleResetPassword = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try {
      const resp = await apiFetch(
        apiBase,
        '/v1/auth/reset-password',
        { method: 'POST', body: JSON.stringify({ token: resetToken.trim(), newPassword }) },
        false,
      );
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Password reset failed');
      setNewPassword('');
      setResetToken('');
      if (typeof window !== 'undefined' && window.location.search.includes('reset=')) {
        window.history.replaceState({}, '', window.location.pathname);
      }
      setAuthTab('login');
      onToast(
        data.vaultPreserved
          ? 'Password updated! Easy Recovery vault preserved.'
          : 'Password updated! Use your 24-character Recovery Key to unwrap prior Zero-Knowledge backups.',
        'success',
      );
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleLogout = async () => {
    const rt = transport.isDesktop ? await getDesktopRefreshToken() : null;
    await apiFetch(
      apiBase,
      '/v1/auth/logout',
      {
        method: 'POST',
        ...(rt ? { body: JSON.stringify({ refreshToken: rt }) } : {}),
      },
      false,
    ).catch(() => {});
    await clearNativeAuthTokens(false);
    await clearSyncOnSignOut();
    clearAuthState(true);
    setVaultPass('');
    onToast('Signed out.', 'info');
  };

  const handlePushVault = async () => {
    if (!auth.user || !vaultPass) {
      onToast('Enter your vault password before pushing.', 'error');
      return;
    }
    setBusy(true);
    try {
      const body = await transport.vaultPrepareCloudPush(
        auth.user.email,
        vaultPass,
        vaultVersion,
        auth.user.recoveryMode,
      );
      const resp = await apiFetch(apiBase, '/v1/vault', {
        method: 'PUT',
        body: JSON.stringify(body),
      });
      const data = await resp.json();
      if (resp.status === 409) {
        onToast('Cloud vault has a newer version — click Pull & Restore first.', 'error');
        return;
      }
      if (!resp.ok) throw new Error(data.error || 'Push failed');
      setVaultVersion(data.version ?? vaultVersion + 1);
      onToast(`Encrypted vault pushed (v${data.version ?? vaultVersion + 1}).`, 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handlePullVault = async () => {
    if (!auth.user || !vaultPass) {
      onToast('Enter your vault password before pulling.', 'error');
      return;
    }
    setBusy(true);
    try {
      const resp = await apiFetch(apiBase, '/v1/vault');
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Pull failed');
      if (!data.vault) {
        onToast('No cloud vault backup found yet — push one first.', 'info');
        return;
      }
      const count = await transport.vaultApplyCloudPull(
        {
          ciphertextB64: data.vault.ciphertextB64,
          nonceB64: data.vault.nonceB64,
          kdfSaltB64: data.vault.kdfSaltB64,
          clientWrappedDekB64: data.vault.clientWrappedDekB64,
        },
        auth.user.email,
        vaultPass,
      );
      setVaultVersion(data.vault.version ?? 0);
      setSnapshotCount(Array.isArray(data.snapshots) ? data.snapshots.length : 0);
      onVaultRestored?.();
      onToast(`Restored encrypted vault v${data.vault.version} (${count} item(s) merged).`, 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleExportOffline = async () => {
    if (backupPass.length < 8) {
      onToast('Enter a backup passphrase (8+ characters).', 'error');
      return;
    }
    setBusy(true);
    try {
      const saved = await transport.vaultExportBackupFile(backupPass);
      setBackupPass('');
      onToast(`Encrypted backup saved: ${saved}`, 'success');
    } catch (err) {
      if (!String(err).includes('cancelled')) onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleImportOffline = async (envelopeJson?: string) => {
    if (backupPass.length < 8) {
      onToast('Enter the backup passphrase (8+ characters).', 'error');
      return;
    }
    setBusy(true);
    try {
      const count = await transport.vaultImportBackupFile(backupPass, envelopeJson);
      setBackupPass('');
      onVaultRestored?.();
      onToast(`Imported encrypted backup (${count} item(s) merged).`, 'success');
    } catch (err) {
      if (!String(err).includes('cancelled')) onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleStart2faSetup = async () => {
    const resp = await apiFetch(apiBase, '/v1/auth/2fa/setup', { method: 'POST' });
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
    const resp = await apiFetch(apiBase, '/v1/auth/2fa/enable', {
      method: 'POST',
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
    updateAuthUser({ totpEnabled: true });
    onToast('2FA enabled! Save your 8 single-use backup codes.', 'success');
  };

  const handleRevokeTrustedDevices = async () => {
    const resp = await apiFetch(apiBase, '/v1/auth/2fa/trusted-devices', { method: 'DELETE' });
    const data = await resp.json().catch(() => ({}));
    if (resp.ok) {
      await clearNativeAuthTokens(true);
      onToast(`Revoked ${data.revoked ?? 0} trusted 2FA device(s).`, 'info');
    } else {
      onToast(data.error || 'Failed to revoke trusted devices', 'error');
    }
  };

  const handleSwitchMode = async () => {
    if (!switchTarget || !auth.user) return;
    const resp = await apiFetch(apiBase, '/v1/vault/recovery-mode', {
      method: 'PUT',
      body: JSON.stringify({ targetMode: switchTarget, pruneSnapshots: false }),
    });
    const data = await resp.json();
    if (!resp.ok) {
      onToast(data.error || 'Mode switch failed', 'error');
      return;
    }
    updateAuthUser({ recoveryMode: switchTarget });
    setSwitchTarget(null);
    onToast(
      switchTarget === 'zero_knowledge'
        ? 'Switched to Zero-Knowledge mode — server recovery DEK wiped atomically.'
        : 'Switched to Easy Recovery mode.',
      'success',
    );
  };

  const handleExport = async () => {
    const resp = await apiFetch(apiBase, '/v1/account/export');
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
    const resp = await apiFetch(apiBase, '/v1/account', { method: 'DELETE' });
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok) {
      onToast(data.error || 'Delete failed', 'error');
      return;
    }
    await clearNativeAuthTokens(true);
    await clearSyncOnSignOut();
    updateAuthUser({
      deletionRequestedAt: data.deletionRequestedAt ?? new Date().toISOString(),
      deletionScheduledAt: data.deletionScheduledAt ?? new Date(Date.now() + 30 * 86400_000).toISOString(),
    });
    setVaultPass('');
    setDeleteOpen(false);
    setDeleteEmailConfirm('');
    onToast('Account scheduled for deletion in 30 days.', 'info');
  };

  const offlineBackupCard = (
    <section className="settings-section">
      <h2><Upload size={14} style={{ verticalAlign: -2, marginRight: 6 }} />Offline Encrypted Backup (.easyssh)</h2>
      <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)' }}>
        Compatible across Windows, Web, and Android (Argon2id + HKDF-SHA256 + AES-256-GCM). Files stay under your control.
      </p>
      <div className="field">
        <label htmlFor="offline-pass">Backup Passphrase (8+ chars)</label>
        <input
          id="offline-pass"
          type="password"
          className="input"
          value={backupPass}
          onChange={(e) => setBackupPass(e.target.value)}
          placeholder="Used to encrypt/decrypt .easyssh file"
        />
      </div>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        <button type="button" className="btn" disabled={busy} onClick={handleExportOffline}>
          <Download size={14} /> Export .easyssh
        </button>
        <button
          type="button"
          className="btn"
          disabled={busy}
          onClick={() => {
            if (transport.isDesktop) {
              handleImportOffline();
            } else {
              fileInputRef.current?.click();
            }
          }}
        >
          <Upload size={14} /> Import .easyssh
        </button>
        <input
          ref={fileInputRef}
          type="file"
          accept=".easyssh,.json"
          style={{ display: 'none' }}
          onChange={async (e) => {
            const f = e.target.files?.[0];
            e.target.value = '';
            if (!f) return;
            const text = await f.text();
            await handleImportOffline(text);
          }}
        />
      </div>
    </section>
  );

  if (auth.user && auth.accessToken && !fullScreenGate) {
    const user = auth.user;
    return (
      <div className="page-scroll">
        <div className="page-header">
          <div>
            <h1 className="page-title">Account &amp; Encrypted Sync</h1>
            <p className="page-subtitle">Signed in as {user.email}</p>
          </div>
          <button type="button" className="btn" onClick={handleLogout}>
            <LogOut size={14} /> Sign Out
          </button>
        </div>

        <div className="settings-stack">
          <section className="settings-section">
            <h2><CloudUpload size={15} style={{ verticalAlign: -2, marginRight: 6 }} />Automatic Cloud Sync</h2>
            <SkeletonRegion label="Loading cloud vault metadata" busy={vaultMetaLoading && vaultVersion === 0}>
              {vaultMetaLoading && vaultVersion === 0 ? (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                  <SkeletonBox width="72%" height={13} />
                  <SkeletonBox width="48%" height={12} />
                </div>
              ) : (
                <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)' }}>
                  Auto-syncs on launch, every 30 minutes, on every SSH disconnect, and when exiting.{' '}
                  Cloud version: <strong>v{syncState.cloudVersion || vaultVersion}</strong> · Snapshots:{' '}
                  <strong>{syncState.snapshotCount || snapshotCount}/10</strong>
                  {syncState.lastSyncedAtUtc
                    ? ` · Last synced: ${new Date(syncState.lastSyncedAtUtc).toLocaleString()}`
                    : ''}
                  {!transport.isDesktop && ' · Active session also unlocks live /ws/ssh connections.'}
                </p>
              )}
            </SkeletonRegion>
            {syncState.stage === 'needs_unlock' && (
              <div className="alert alert-warning">
                <AlertTriangle size={15} />
                <span>Enter your account password once below to unlock automatic encrypted cloud sync on this device.</span>
              </div>
            )}
            {syncState.error && (
              <div className="alert alert-danger">
                <ShieldAlert size={15} />
                <span>{syncState.error}</span>
              </div>
            )}
            <div className="field">
              <label htmlFor="vault-pass">Vault Encryption Password (only needed to unlock or override)</label>
              <input
                id="vault-pass"
                type="password"
                className="input"
                autoComplete="current-password"
                value={vaultPass}
                onChange={(e) => setVaultPass(e.target.value)}
                placeholder="Your EasySSH password to unlock/encrypt vault"
              />
            </div>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
              <button
                type="button"
                className="btn btn-primary"
                disabled={busy || syncState.stage === 'syncing'}
                onClick={async () => {
                  setBusy(true);
                  try {
                    if (vaultPass) await rememberSyncPassword(vaultPass);
                    const stage = await syncNow(apiBase, vaultPass ? 'unlock' : 'manual');
                    if (stage === 'synced') onToast('Cloud & local vaults are in sync.', 'success');
                    else if (stage === 'needs_unlock') onToast('Enter your password above first.', 'error');
                  } finally {
                    setBusy(false);
                  }
                }}
              >
                <RefreshCw size={14} /> {syncState.stage === 'syncing' ? 'Syncing…' : 'Sync Now'}
              </button>
              <button type="button" className="btn" disabled={busy} onClick={handlePushVault}>
                <CloudUpload size={14} /> Force Push
              </button>
              <button type="button" className="btn" disabled={busy} onClick={handlePullVault}>
                <CloudDownload size={14} /> Force Pull
              </button>
              {onOpenRecycleBin && (
                <button type="button" className="btn" onClick={onOpenRecycleBin}>
                  <Trash2 size={14} /> Recycle Bin{recycleCount > 0 ? ` (${recycleCount})` : ''}
                </button>
              )}
              <button
                type="button"
                className="btn"
                onClick={async () => {
                  const rk = await transport.vaultGenerateRecoveryKey();
                  setRecoveryKeyModal(rk);
                }}
              >
                <KeyRound size={14} /> Generate Recovery Key
              </button>
            </div>
          </section>

          {offlineBackupCard}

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
            <div className="settings-row" style={{ flexWrap: 'wrap', gap: 10 }}>
              <div>
                <strong>Status: {user.totpEnabled ? 'Enabled (RFC 6238)' : 'Disabled'}</strong>
                <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                  Scan QR code in any authenticator app + 8 single-use hashed backup codes.
                </div>
              </div>
              <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                {user.totpEnabled ? (
                  <>
                    <button type="button" className="btn btn-sm" onClick={handleRevokeTrustedDevices}>
                      Revoke Trusted Devices
                    </button>
                    <button
                      type="button"
                      className="btn btn-danger btn-sm"
                      onClick={async () => {
                        const resp = await apiFetch(apiBase, '/v1/auth/2fa/disable', { method: 'POST' });
                        if (resp.ok) {
                          await clearNativeAuthTokens(true);
                          updateAuthUser({ totpEnabled: false });
                          onToast('2FA disabled and trusted devices cleared.', 'info');
                        }
                      }}
                    >
                      Disable 2FA
                    </button>
                  </>
                ) : (
                  <button type="button" className="btn btn-primary btn-sm" onClick={handleStart2faSetup}>
                    Enable 2FA
                  </button>
                )}
              </div>
            </div>
          </section>

          <section className="settings-section">
            <h2>Privacy, Export &amp; Hard Delete</h2>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
              <button type="button" className="btn" onClick={handleExport}>
                <Download size={14} /> Export Account Data (JSON)
              </button>
              <button
                type="button"
                className="btn btn-warning"
                onClick={async () => {
                  const r = await apiFetch(apiBase, '/v1/vault', { method: 'DELETE' });
                  if (r.ok) {
                    setVaultVersion(0);
                    setSnapshotCount(0);
                    onToast('Cloud vault deleted (account retained).', 'info');
                  }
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
          open={Boolean(recoveryKeyModal)}
          title="24-Character Recovery Key"
          onClose={() => setRecoveryKeyModal(null)}
          footer={
            <>
              <button type="button" className="btn" onClick={() => recoveryKeyModal && copyWithAutoClear(recoveryKeyModal, 'Recovery Key')}>
                <Copy size={14} /> Copy (auto-clears)
              </button>
              <button type="button" className="btn btn-primary" onClick={() => setRecoveryKeyModal(null)}>Done</button>
            </>
          }
        >
          <div className="alert alert-warning">
            <AlertTriangle size={16} /> Store this key offline in a password manager. EasySSH never transmits it.
          </div>
          <div className="input mono" style={{ textAlign: 'center', fontWeight: 700, letterSpacing: 1 }}>{recoveryKeyModal}</div>
        </Modal>

        <Modal
          open={Boolean(totpSecret)}
          title="Scan QR Code to Enable 2FA"
          onClose={() => { setTotpSecret(null); setOtpauthUrl(null); }}
          footer={
            <>
              <button type="button" className="btn" onClick={() => { setTotpSecret(null); setOtpauthUrl(null); }}>Cancel</button>
              <button type="submit" form="totp-enable-form" className="btn btn-primary">Verify &amp; Enable</button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)' }}>
            Scan this QR code with Google Authenticator, Bitwarden, Authy, 1Password, or any TOTP app:
          </p>
          {otpauthUrl && (
            <div
              style={{
                background: '#ffffff',
                padding: 16,
                borderRadius: 12,
                alignSelf: 'center',
                display: 'inline-flex',
                boxShadow: '0 1px 4px rgba(0,0,0,0.12)',
              }}
            >
              <QRCodeSVG value={otpauthUrl} size={188} level="M" includeMargin />
            </div>
          )}
          <details style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
            <summary style={{ cursor: 'pointer' }}>Can&apos;t scan? Enter setup key manually</summary>
            <div style={{ display: 'flex', gap: 8, marginTop: 8, alignItems: 'center' }}>
              <div className="input mono" style={{ flex: 1, wordBreak: 'break-all' }}>{totpSecret}</div>
              <button
                type="button"
                className="btn btn-sm"
                onClick={() => totpSecret && copyWithAutoClear(totpSecret, '2FA setup key')}
              >
                <Copy size={13} /> Copy
              </button>
            </div>
          </details>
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
          footer={
            <>
              <button
                type="button"
                className="btn"
                onClick={() => backupCodes && copyWithAutoClear(backupCodes.join('\n'), 'Backup codes')}
              >
                <Copy size={14} /> Copy All
              </button>
              <button type="button" className="btn btn-primary" onClick={() => setBackupCodes(null)}>I Have Saved These</button>
            </>
          }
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
            <ShieldAlert size={16} /> Schedules permanent deletion in <strong>30 days</strong> and pauses all sync/relay sessions. Sign back in within 30 days to cancel; after 30 days, your account, vault, snapshots, devices, and 2FA codes are permanently erased.
          </div>
          <div className="field">
            <label htmlFor="del-email">Type <code>{user.email}</code> to confirm</label>
            <input id="del-email" className="input" value={deleteEmailConfirm} onChange={(e) => setDeleteEmailConfirm(e.target.value)} />
          </div>
        </Modal>
      </div>
    );
  }

  const authCard = (
    <div className="settings-stack" style={{ width: '100%', maxWidth: 460 }}>
      {challengeId ? (
        <section className="settings-section">
          <h2>Two-Factor Verification</h2>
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
            <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 13, cursor: 'pointer' }}>
              <input
                type="checkbox"
                checked={trustDevice30Days}
                onChange={(e) => setTrustDevice30Days(e.target.checked)}
              />
              <span>Skip 2FA on this device for 30 days</span>
            </label>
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
            <button type="button" className={authTab === 'reset' ? 'active' : ''} onClick={() => setAuthTab('reset')}>Reset</button>
          </div>

          {authTab === 'login' && (
            <form onSubmit={handleLogin} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div className="field">
                <label htmlFor="login-email">Email</label>
                <input id="login-email" name="email" type="email" className="input" autoComplete="username" spellCheck={false} value={email} onChange={(e) => setEmail(e.target.value)} required />
              </div>
              <div className="field">
                <label htmlFor="login-password">Password</label>
                <div className="input-with-btn">
                  <input id="login-password" name="password" type={showPass ? 'text' : 'password'} className="input" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required />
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
                <input id="reg-email" name="email" type="email" className="input" autoComplete="username" spellCheck={false} value={email} onChange={(e) => setEmail(e.target.value)} required />
              </div>
              <div className="field">
                <label htmlFor="reg-password">New Password (10+ chars)</label>
                <div className="input-with-btn">
                  <input id="reg-password" name="new-password" type={showPass ? 'text' : 'password'} className="input" autoComplete="new-password" minLength={10} value={password} onChange={(e) => setPassword(e.target.value)} required />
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
              <button type="submit" className="btn btn-primary" disabled={busy}>Send Reset Link</button>
            </form>
          )}

          {authTab === 'reset' && (
            <form onSubmit={handleResetPassword} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div className="field">
                <label htmlFor="rst-tok">Reset Token</label>
                <input id="rst-tok" className="input mono" value={resetToken} onChange={(e) => setResetToken(e.target.value)} required />
              </div>
              <div className="field">
                <label htmlFor="rst-pwd">New Password (10+ chars)</label>
                <input id="rst-pwd" type="password" className="input" autoComplete="new-password" minLength={10} value={newPassword} onChange={(e) => setNewPassword(e.target.value)} required />
              </div>
              <button type="submit" className="btn btn-primary" disabled={busy}>Reset Password</button>
            </form>
          )}

          {onContinueOffline && (
            <button type="button" className="btn btn-ghost" onClick={onContinueOffline}>
              Continue Offline (Local Only)
            </button>
          )}

          <div style={{ fontSize: 11.5, color: 'var(--text-secondary)', display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <a href={transport.isDesktop ? `${apiBase}/privacy` : '/privacy'} target="_blank" rel="noreferrer" style={{ color: 'var(--accent)' }}>Privacy Policy</a>
            <a href={transport.isDesktop ? `${apiBase}/eula` : '/eula'} target="_blank" rel="noreferrer" style={{ color: 'var(--accent)' }}>EULA</a>
            <a href={transport.isDesktop ? `${apiBase}/tnc` : '/tnc'} target="_blank" rel="noreferrer" style={{ color: 'var(--accent)' }}>Terms</a>
            <a href={transport.isDesktop ? `${apiBase}/account/delete` : '/account/delete'} target="_blank" rel="noreferrer" style={{ color: 'var(--accent)' }}>Deletion Info</a>
          </div>
        </section>
      )}
    </div>
  );

  if (fullScreenGate) {
    return (
      <div
        style={{
          height: '100%',
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: 'center',
          padding: 24,
          background: 'var(--bg-canvas)',
          overflowY: 'auto',
          gap: 16,
        }}
      >
        <div className="brand" style={{ fontSize: 20 }}>
          <img src="/favicon.svg" alt="" className="brand-mark" style={{ width: 32, height: 32 }} />
          <span>EasySSH</span>
        </div>
        <p style={{ margin: 0, fontSize: 13, color: 'var(--text-secondary)', textAlign: 'center', maxWidth: 420 }}>
          Sign in to stay connected across sessions, sync encrypted backups, and unlock the SSH workspace.
        </p>
        {authCard}
      </div>
    );
  }

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title">Account &amp; Encrypted Sync</h1>
          <p className="page-subtitle">
            Optional self-hosted sync on <code>{apiBase}</code>. Signed-out desktop/Android apps make zero outbound calls.
          </p>
        </div>
      </div>

      <div className="settings-stack" style={{ maxWidth: 520 }}>
        {authCard}
        {offlineBackupCard}
      </div>
    </div>
  );
}
