import { apiFetch, clientHeaderValue, getAuthState } from './authStore';
import { getTransport } from './transport';
import type { SyncConflictState, VaultSummaryInfo } from './types';

export type SyncReason = 'launch' | 'interval' | 'disconnect' | 'exit' | 'manual' | 'unlock';
export type SyncStage = 'idle' | 'syncing' | 'synced' | 'conflict' | 'needs_unlock' | 'error';

export interface SyncStateSnapshot {
  stage: SyncStage;
  cloudVersion: number;
  snapshotCount: number;
  lastSyncedAtUtc: string | null;
  error: string | null;
  conflict: SyncConflictState | null;
}

let state: SyncStateSnapshot = {
  stage: 'idle',
  cloudVersion: 0,
  snapshotCount: 0,
  lastSyncedAtUtc: null,
  error: null,
  conflict: null,
};

const listeners = new Set<(s: SyncStateSnapshot) => void>();
let inFlight: Promise<SyncStage> | null = null;
let ramSecret: string | null = null;
let onVaultUpdatedCb: (() => void) | null = null;

function notify() {
  for (const fn of listeners) {
    fn(state);
  }
}

export function setOnVaultUpdated(cb: (() => void) | null) {
  onVaultUpdatedCb = cb;
}

export function getSyncState(): SyncStateSnapshot {
  return state;
}

export function subscribeSync(listener: (s: SyncStateSnapshot) => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function formatTzOffset(offsetMins: number): string {
  const sign = offsetMins >= 0 ? '+' : '-';
  const abs = Math.abs(offsetMins);
  const hh = String(Math.floor(abs / 60)).padStart(2, '0');
  const mm = String(abs % 60).padStart(2, '0');
  return `UTC${sign}${hh}:${mm}`;
}

export function formatAtOffset(utcIso: string | null | undefined, offsetMins: number, label?: string | null): string {
  if (!utcIso) return 'Unknown time';
  const ms = Date.parse(utcIso);
  if (!Number.isFinite(ms)) return utcIso;
  const shifted = new Date(ms + offsetMins * 60_000);
  const y = shifted.getUTCFullYear();
  const m = String(shifted.getUTCMonth() + 1).padStart(2, '0');
  const d = String(shifted.getUTCDate()).padStart(2, '0');
  const hh = String(shifted.getUTCHours()).padStart(2, '0');
  const mm = String(shifted.getUTCMinutes()).padStart(2, '0');
  const ss = String(shifted.getUTCSeconds()).padStart(2, '0');
  const tzTag = label ? `${formatTzOffset(offsetMins)} · ${label}` : formatTzOffset(offsetMins);
  return `${y}-${m}-${d} ${hh}:${mm}:${ss} (${tzTag})`;
}

export function formatConflictTimestampLines(summary: VaultSummaryInfo): {
  currentLocal: string;
  originalSaved: string | null;
} {
  const curOffset = -new Date().getTimezoneOffset();
  const curTzName =
    (typeof Intl !== 'undefined' && Intl.DateTimeFormat?.().resolvedOptions?.().timeZone) || null;
  const currentLocal = formatAtOffset(summary.savedAtUtc, curOffset, curTzName);
  const origOff = summary.savedTzOffsetMinutes;
  const origTz = summary.savedTzName;
  const differs =
    (origOff != null && origOff !== curOffset) ||
    Boolean(origTz && curTzName && origTz !== curTzName);
  const originalSaved =
    differs && origOff != null
      ? formatAtOffset(summary.savedAtUtc, origOff, origTz)
      : differs && origTz
        ? `${formatAtOffset(summary.savedAtUtc, curOffset, origTz)}`
        : null;
  return { currentLocal, originalSaved };
}

export async function rememberSyncPassword(password: string | null): Promise<void> {
  ramSecret = password || null;
  await getTransport().syncSetSecret(password || null);
}

export async function clearSyncOnSignOut(): Promise<void> {
  ramSecret = null;
  await getTransport().syncSetSecret(null);
  state = {
    stage: 'idle',
    cloudVersion: 0,
    snapshotCount: 0,
    lastSyncedAtUtc: null,
    error: null,
    conflict: null,
  };
  notify();
}

async function resolveSecret(): Promise<string | null> {
  if (ramSecret) return ramSecret;
  const stored = await getTransport().syncGetSecret();
  if (stored) ramSecret = stored;
  return stored;
}

async function runSyncInternal(apiBase: string, _reason: SyncReason): Promise<SyncStage> {
  const auth = getAuthState();
  const transport = getTransport();
  if (!auth.accessToken || !auth.user || auth.user.deletionScheduledAt) {
    return 'idle';
  }

  await transport.syncFlushLocal().catch(() => {});

  const secret = await resolveSecret();
  if (!secret) {
    state = { ...state, stage: 'needs_unlock', error: null };
    notify();
    return 'needs_unlock';
  }

  state = { ...state, stage: 'syncing', error: null };
  notify();

  try {
    const status = await transport.syncGetStatus();
    const localSummary = status.localSummary;

    const getResp = await apiFetch(apiBase, '/v1/vault');
    if (!getResp.ok) {
      const errData = await getResp.json().catch(() => ({}));
      throw new Error(errData.error || `Vault fetch failed (${getResp.status})`);
    }
    const getData = await getResp.json();
    const snapCount = Array.isArray(getData.snapshots) ? getData.snapshots.length : 0;
    const cloudVault = getData.vault ?? null;

    if (!cloudVault) {
      const hasLocalData =
        localSummary.activeHosts > 0 ||
        localSummary.activeKeys > 0 ||
        localSummary.recycleBinCount > 0;
      if (!hasLocalData) {
        await transport.syncMarkPushed(localSummary.hash, 0);
        state = {
          stage: 'synced',
          cloudVersion: 0,
          snapshotCount: snapCount,
          lastSyncedAtUtc: new Date().toISOString(),
          error: null,
          conflict: null,
        };
        notify();
        return 'synced';
      }
      const body = await transport.vaultPrepareCloudPush(
        auth.user.email,
        secret,
        0,
        auth.user.recoveryMode,
      );
      const putResp = await apiFetch(apiBase, '/v1/vault', {
        method: 'PUT',
        body: JSON.stringify(body),
      });
      if (putResp.status === 409) {
        return runSyncInternal(apiBase, 'manual');
      }
      const putData = await putResp.json();
      if (!putResp.ok) throw new Error(putData.error || `Vault upload failed (${putResp.status})`);
      const ver = Number(putData.version ?? 1);
      await transport.syncMarkPushed(localSummary.hash, ver);
      state = {
        stage: 'synced',
        cloudVersion: ver,
        snapshotCount: Math.max(snapCount, 1),
        lastSyncedAtUtc: new Date().toISOString(),
        error: null,
        conflict: null,
      };
      notify();
      return 'synced';
    }

    const preview = await transport.syncDecryptCloudPreview(
      cloudVault,
      auth.user.email,
      secret,
    );
    const cloudVer = Number(cloudVault.version ?? 1);
    const cloudHash = preview.summary.hash;

    if (localSummary.hash === cloudHash) {
      await transport.syncMarkPushed(localSummary.hash, cloudVer);
      state = {
        stage: 'synced',
        cloudVersion: cloudVer,
        snapshotCount: snapCount,
        lastSyncedAtUtc: new Date().toISOString(),
        error: null,
        conflict: null,
      };
      notify();
      return 'synced';
    }

    const lastHash = status.meta.lastSyncedHash ?? null;
    const lastVer = status.meta.lastSyncedCloudVersion ?? null;
    const localIsEmpty =
      localSummary.activeHosts === 0 &&
      localSummary.activeKeys === 0 &&
      localSummary.recycleBinCount === 0;
    const localClean =
      !status.meta.localDirty || (lastHash !== null && localSummary.hash === lastHash);

    // Fast-forward 1: fresh or unmodified local device -> adopt Cloud cleanly
    if ((localIsEmpty && !status.meta.localDirty) || (localClean && cloudVer !== lastVer)) {
      await transport.syncApplyCloudPayload(preview.payloadJson, cloudVer);
      state = {
        stage: 'synced',
        cloudVersion: cloudVer,
        snapshotCount: snapCount,
        lastSyncedAtUtc: new Date().toISOString(),
        error: null,
        conflict: null,
      };
      notify();
      onVaultUpdatedCb?.();
      return 'synced';
    }

    // Fast-forward 2: only local changed and Cloud is still at last synced version
    if (lastVer !== null && cloudVer === lastVer) {
      const body = await transport.vaultPrepareCloudPush(
        auth.user.email,
        secret,
        cloudVer,
        auth.user.recoveryMode,
      );
      const putResp = await apiFetch(apiBase, '/v1/vault', {
        method: 'PUT',
        body: JSON.stringify(body),
      });
      if (putResp.status !== 409) {
        const putData = await putResp.json();
        if (!putResp.ok) throw new Error(putData.error || `Vault upload failed (${putResp.status})`);
        const nextVer = Number(putData.version ?? cloudVer + 1);
        await transport.syncMarkPushed(localSummary.hash, nextVer);
        state = {
          stage: 'synced',
          cloudVersion: nextVer,
          snapshotCount: snapCount,
          lastSyncedAtUtc: new Date().toISOString(),
          error: null,
          conflict: null,
        };
        notify();
        return 'synced';
      }
      // Fall through to conflict prompt using fresh cloud fetch on next call
      const refetch = await apiFetch(apiBase, '/v1/vault');
      const reData = await refetch.json();
      if (reData?.vault) {
        const rePreview = await transport.syncDecryptCloudPreview(
          reData.vault,
          auth.user.email,
          secret,
        );
        state = {
          stage: 'conflict',
          cloudVersion: Number(reData.vault.version ?? cloudVer),
          snapshotCount: Array.isArray(reData.snapshots) ? reData.snapshots.length : snapCount,
          lastSyncedAtUtc: state.lastSyncedAtUtc,
          error: null,
          conflict: {
            cloudVersion: Number(reData.vault.version ?? cloudVer),
            localSummary,
            cloudSummary: rePreview.summary,
            cloudPayloadJson: rePreview.payloadJson,
          },
        };
        notify();
        return 'conflict';
      }
    }

    // Divergent local vs cloud hashes -> ask user which version to keep!
    state = {
      stage: 'conflict',
      cloudVersion: cloudVer,
      snapshotCount: snapCount,
      lastSyncedAtUtc: state.lastSyncedAtUtc,
      error: null,
      conflict: {
        cloudVersion: cloudVer,
        localSummary,
        cloudSummary: preview.summary,
        cloudPayloadJson: preview.payloadJson,
      },
    };
    notify();
    return 'conflict';
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    const unlockNeeded = /decrypt|wrong key|invalid vault/i.test(msg);
    state = {
      ...state,
      stage: unlockNeeded ? 'needs_unlock' : 'error',
      error: msg,
    };
    notify();
    return state.stage;
  }
}

export async function syncNow(apiBase: string, reason: SyncReason): Promise<SyncStage> {
  if (inFlight) {
    await inFlight.catch(() => 'error');
    if (reason !== 'exit' && reason !== 'disconnect') {
      return state.stage;
    }
  }
  const p = runSyncInternal(apiBase, reason);
  inFlight = p;
  try {
    return await p;
  } finally {
    if (inFlight === p) inFlight = null;
  }
}

export async function resolveSyncConflict(
  apiBase: string,
  choice: 'local' | 'cloud',
): Promise<SyncStage> {
  const conflict = state.conflict;
  const auth = getAuthState();
  const transport = getTransport();
  if (!conflict || !auth.user || !auth.accessToken) return state.stage;

  if (choice === 'cloud') {
    state = { ...state, stage: 'syncing', error: null };
    notify();
    await transport.syncApplyCloudPayload(conflict.cloudPayloadJson, conflict.cloudVersion);
    state = {
      stage: 'synced',
      cloudVersion: conflict.cloudVersion,
      snapshotCount: state.snapshotCount,
      lastSyncedAtUtc: new Date().toISOString(),
      error: null,
      conflict: null,
    };
    notify();
    onVaultUpdatedCb?.();
    return 'synced';
  }

  const secret = await resolveSecret();
  if (!secret) {
    state = { ...state, stage: 'needs_unlock', error: 'Enter your vault password to push.' };
    notify();
    return 'needs_unlock';
  }

  state = { ...state, stage: 'syncing', error: null };
  notify();
  try {
    const body = await transport.vaultPrepareCloudPush(
      auth.user.email,
      secret,
      conflict.cloudVersion,
      auth.user.recoveryMode,
    );
    const putResp = await apiFetch(apiBase, '/v1/vault', {
      method: 'PUT',
      body: JSON.stringify(body),
    });
    if (putResp.status === 409) {
      state = { ...state, conflict: null };
      return syncNow(apiBase, 'manual');
    }
    const putData = await putResp.json();
    if (!putResp.ok) throw new Error(putData.error || `Push failed (${putResp.status})`);
    const nextVer = Number(putData.version ?? conflict.cloudVersion + 1);
    await transport.syncMarkPushed(conflict.localSummary.hash, nextVer);
    state = {
      stage: 'synced',
      cloudVersion: nextVer,
      snapshotCount: state.snapshotCount,
      lastSyncedAtUtc: new Date().toISOString(),
      error: null,
      conflict: null,
    };
    notify();
    return 'synced';
  } catch (err) {
    state = {
      ...state,
      stage: 'error',
      error: err instanceof Error ? err.message : String(err),
    };
    notify();
    return 'error';
  }
}

export function buildBestEffortKeepaliveSync(apiBase: string): void {
  // Fast non-blocking local IndexedDB snapshot trigger on pagehide
  getTransport().syncFlushLocal().catch(() => {});
  const auth = getAuthState();
  if (!auth.accessToken || !auth.user || auth.user.deletionScheduledAt || !ramSecret) return;
  if (!state || state.stage === 'conflict') return;
  void getTransport()
    .syncGetStatus()
    .then(async (status) => {
      if (!status.meta.localDirty || !ramSecret || !auth.user) return;
      const expected = status.meta.lastSyncedCloudVersion ?? state.cloudVersion ?? 0;
      const body = await getTransport().vaultPrepareCloudPush(
        auth.user.email,
        ramSecret,
        expected,
        auth.user.recoveryMode,
      );
      await fetch(`${apiBase}/v1/vault`, {
        method: 'PUT',
        keepalive: true,
        credentials: 'include',
        headers: {
          'Content-Type': 'application/json',
          'X-EasySSH-Client': clientHeaderValue(),
          Authorization: `Bearer ${auth.accessToken}`,
        },
        body: JSON.stringify(body),
      }).catch(() => {});
    })
    .catch(() => {});
}
