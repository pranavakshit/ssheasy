import { useEffect, useState } from 'react';
import { LogOut, RotateCcw, ShieldAlert } from 'lucide-react';
import {
  apiFetch,
  clearAuthState,
  clearNativeAuthTokens,
  getDesktopRefreshToken,
  setAuthState,
  type AccountUser,
} from '../platform/authStore';
import { clearSyncOnSignOut } from '../platform/syncEngine';
import { getTransport } from '../platform/transport';

interface AccountDeletionScreenProps {
  apiBase: string;
  user: AccountUser;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
  onRestored: () => void;
}

export function formatDeletionCountdown(scheduledAtIso: string, nowMs = Date.now()): {
  formatted: string;
  expired: boolean;
} {
  const targetMs = Date.parse(scheduledAtIso);
  if (!Number.isFinite(targetMs)) {
    return { formatted: '00:00:00:00 left', expired: false };
  }
  const diffSec = Math.max(0, Math.floor((targetMs - nowMs) / 1000));
  const dd = Math.floor(diffSec / 86400);
  const hh = Math.floor((diffSec % 86400) / 3600);
  const mm = Math.floor((diffSec % 3600) / 60);
  const ss = diffSec % 60;
  const pad = (n: number) => String(n).padStart(2, '0');
  return {
    formatted: `${pad(dd)}:${pad(hh)}:${pad(mm)}:${pad(ss)} left`,
    expired: targetMs <= nowMs,
  };
}

export function AccountDeletionScreen({
  apiBase,
  user,
  onToast,
  onRestored,
}: AccountDeletionScreenProps) {
  const transport = getTransport();
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    const id = window.setInterval(() => setNowMs(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, []);

  const scheduledIso = user.deletionScheduledAt || new Date(Date.now() + 30 * 86400_000).toISOString();
  const { formatted, expired } = formatDeletionCountdown(scheduledIso, nowMs);

  const handleCancelDeletion = async () => {
    setBusy(true);
    try {
      const resp = await apiFetch(apiBase, '/v1/account/cancel-deletion', {
        method: 'POST',
      });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) {
        throw new Error(data.error || `Failed (${resp.status})`);
      }
      setAuthState({ accessToken: data.accessToken, user: data.user });
      onToast('Account deletion cancelled — account restored!', 'success');
      onRestored();
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleSignOut = async () => {
    setBusy(true);
    try {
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
    } finally {
      setBusy(false);
    }
  };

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
      }}
    >
      <div className="settings-section" style={{ width: 'min(480px, 100%)', padding: 28, gap: 16 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          <ShieldAlert size={26} color="var(--danger)" />
          <div>
            <h1 style={{ margin: 0, fontSize: 19 }}>Account Deletion Requested</h1>
            <div className="mono" style={{ fontSize: 12.5, color: 'var(--text-secondary)' }}>
              {user.email}
            </div>
          </div>
        </div>

        <p style={{ margin: 0, fontSize: 13.5, color: 'var(--text-secondary)', lineHeight: 1.55 }}>
          Deletion was requested for <strong>{user.email}</strong>. Your account, encrypted cloud vault,
          all 10 snapshots, device sessions, and 2FA data will be permanently deleted in:
        </p>

        <div
          className="mono"
          style={{
            padding: '16px 12px',
            borderRadius: 10,
            background: 'var(--bg-subtle)',
            border: '1px solid var(--border)',
            textAlign: 'center',
            fontSize: 22,
            fontWeight: 700,
            color: 'var(--danger)',
            letterSpacing: 1,
          }}
        >
          {expired ? '00:00:00:00 left (finalizing purge)' : formatted}
        </div>

        <div style={{ fontSize: 12, color: 'var(--text-muted)', textAlign: 'center' }}>
          Scheduled deletion time: {new Date(scheduledIso).toLocaleString()}
        </div>

        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          {!expired && (
            <button
              type="button"
              className="btn btn-primary"
              disabled={busy}
              onClick={handleCancelDeletion}
            >
              <RotateCcw size={15} />
              Cancel Deletion &amp; Restore Account
            </button>
          )}
          <button type="button" className="btn" disabled={busy} onClick={handleSignOut}>
            <LogOut size={15} />
            Sign Out
          </button>
        </div>
      </div>
    </div>
  );
}
