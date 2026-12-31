import { useEffect, useState } from 'react';
import { LogOut, RotateCcw, Send, ShieldAlert, Trash2 } from 'lucide-react';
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
  const [note, setNote] = useState('');

  useEffect(() => {
    const id = window.setInterval(() => setNowMs(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, []);

  const scheduledIso = user.deletionScheduledAt || new Date(Date.now() + 180 * 86400_000).toISOString();
  const { formatted, expired } = formatDeletionCountdown(scheduledIso, nowMs);
  const requestedMs = Date.parse(user.deletionRequestedAt || '');
  const elapsedDays = Number.isFinite(requestedMs)
    ? Math.max(0, Math.floor((nowMs - requestedMs) / 86400_000))
    : 0;
  const canSelfCancel = Boolean(user.isOwner || user.selfCancelAllowed !== false && elapsedDays < 30);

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

  const handleSubmitRetentionRequest = async (kind: 'restore' | 'permanent_wipe') => {
    setBusy(true);
    try {
      const resp = await apiFetch(apiBase, '/v1/account/retention/request', {
        method: 'POST',
        body: JSON.stringify({ kind, note }),
      });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) {
        throw new Error(data.error || `Request failed (${resp.status})`);
      }
      setNote('');
      if (data.autoApprovedOwner) {
        onToast(
          kind === 'restore'
            ? 'Owner account restored immediately.'
            : 'Permanent wipe executed for owner request.',
          'success',
        );
        if (kind === 'restore') onRestored();
      } else {
        onToast(
          kind === 'restore'
            ? 'Restoration request submitted for review.'
            : 'Permanent wipe request submitted for review.',
          'success',
        );
      }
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
      <div className="settings-section" style={{ width: 'min(500px, 100%)', padding: 28, gap: 16 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          <ShieldAlert size={26} color="var(--danger)" />
          <div>
            <h1 style={{ margin: 0, fontSize: 19 }}>
              {canSelfCancel ? 'Account Deletion Scheduled (Days 0–30)' : 'Extended Retention Window (Days 31–180)'}
            </h1>
            <div className="mono" style={{ fontSize: 12.5, color: 'var(--text-secondary)' }}>
              {user.email}
            </div>
          </div>
        </div>

        <p style={{ margin: 0, fontSize: 13.5, color: 'var(--text-secondary)', lineHeight: 1.55 }}>
          {canSelfCancel
            ? 'You are within the 30-day self-service cancellation window. After Day 30, data moves to the Day 31–180 retention window before permanent purge on Day 181.'
            : 'The 30-day self-service cancellation window has passed. Between Days 31 and 180, you may submit a request to restore your account or permanently wipe your data. On Day 181, all data is purged automatically.'}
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
          Permanent purge date (Day 181): {new Date(scheduledIso).toLocaleString()}
        </div>

        {!canSelfCancel && !expired && (
          <div className="field">
            <label htmlFor="retention-note">Optional Note for Review</label>
            <textarea
              id="retention-note"
              className="textarea"
              value={note}
              onChange={(e) => setNote(e.target.value)}
              placeholder="Explain why you want to restore or permanently erase this account..."
              maxLength={400}
            />
          </div>
        )}

        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          {!expired && canSelfCancel && (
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
          {!expired && !canSelfCancel && (
            <>
              <button
                type="button"
                className="btn btn-primary"
                disabled={busy}
                onClick={() => handleSubmitRetentionRequest('restore')}
              >
                <Send size={14} />
                Request Account Restoration
              </button>
              <button
                type="button"
                className="btn btn-danger"
                disabled={busy}
                onClick={() => handleSubmitRetentionRequest('permanent_wipe')}
              >
                <Trash2 size={14} />
                Request Permanent Wipe Now
              </button>
            </>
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
