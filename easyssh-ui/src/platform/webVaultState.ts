import type {
  AppPreferences,
  ConnectionProfile,
  KnownHostEntry,
  RecycleBinItem,
  StoredKeyBlob,
  SyncMetaState,
} from './types';
import { webSecureCache } from './webSecureCache';

export interface WebSecret {
  password?: string;
  passphrase?: string;
}

export interface WebKeyRecord extends StoredKeyBlob {
  fingerprint: string;
  warning?: string;
}

export interface VaultPayload {
  schemaVersion: number;
  exportedAt: string;
  savedAtUtc?: string | null;
  savedTzOffsetMinutes?: number | null;
  savedTzName?: string | null;
  profiles: ConnectionProfile[];
  secrets: Record<string, WebSecret>;
  keys: WebKeyRecord[];
  knownHosts: KnownHostEntry[];
  preferences: AppPreferences;
}

export const DEFAULT_PREFS: AppPreferences = {
  themeMode: 'system',
  scrollbackLines: 10000,
  monitorIntervalSecs: 2,
  sftpPollSecs: 3,
  clipboardClearSecs: 30,
  syncServerUrl: 'https://api.pranavakshit.in/easyssh',
  biometricLockEnabled: false,
  appLockTimeoutSecs: 0,
  autoDisconnectMins: 0,
  flagSecureEnabled: true,
  customEnvTags: [],
};

// In-memory Web client state; mirrored to encrypted IndexedDB cache (non-extractable WebCrypto key)
// so browser refreshes/closes keep local changes safe without writing plaintext to localStorage.
export const webState = {
  profiles: new Map<string, ConnectionProfile>(),
  secrets: new Map<string, WebSecret>(),
  keys: new Map<string, WebKeyRecord>(),
  knownHosts: new Map<string, KnownHostEntry>(),
  prefs: { ...DEFAULT_PREFS } as AppPreferences,
  syncMeta: {
    lastSyncedHash: null,
    lastSyncedCloudVersion: null,
    lastSyncedAtUtc: null,
    localSavedAtUtc: null,
    localSavedTzOffsetMinutes: null,
    localSavedTzName: null,
    localDirty: false,
  } as SyncMetaState,
};

let cacheLoaded = false;

export function currentTzInfo(): { offsetMinutes: number; tzName: string } {
  const offsetMinutes = -new Date().getTimezoneOffset();
  const tzName =
    (typeof Intl !== 'undefined' && Intl.DateTimeFormat?.().resolvedOptions?.().timeZone) || 'Local';
  return { offsetMinutes, tzName };
}

export function touchWebLocalChange() {
  const { offsetMinutes, tzName } = currentTzInfo();
  webState.syncMeta.localSavedAtUtc = new Date().toISOString();
  webState.syncMeta.localSavedTzOffsetMinutes = offsetMinutes;
  webState.syncMeta.localSavedTzName = tzName;
  webState.syncMeta.localDirty = true;
}

export function pruneExpiredWebTombstones() {
  const now = Date.now();
  const purgeMs = 180 * 86400_000; // Day 181+ permanently purged
  const dropMs = 210 * 86400_000;
  for (const [id, p] of webState.profiles.entries()) {
    if (!p.deleted) continue;
    const dt = Date.parse(p.deletedAt || p.updatedAt || '');
    if (Number.isFinite(dt)) {
      if (now - dt > dropMs) {
        webState.profiles.delete(id);
        webState.secrets.delete(id);
      } else if (now - dt > purgeMs && !p.purged) {
        p.purged = true;
        webState.secrets.delete(id);
      }
    }
  }
  for (const [id, k] of webState.keys.entries()) {
    if (!k.deleted) continue;
    const dt = Date.parse(k.deletedAt || k.updatedAt || '');
    if (Number.isFinite(dt)) {
      if (now - dt > dropMs) {
        webState.keys.delete(id);
      } else if (now - dt > purgeMs && !k.purged) {
        k.purged = true;
        k.privatePem = '';
        k.publicKey = '';
        k.passphrase = null;
      }
    }
  }
}

export async function flushWebSecureCache(): Promise<void> {
  pruneExpiredWebTombstones();
  const snapshot = JSON.stringify({
    vault: exportWebVaultPayload(),
    syncMeta: webState.syncMeta,
  });
  await webSecureCache.saveVaultSnapshotJson(snapshot);
}

export async function hydrateWebSecureCacheOnce(): Promise<void> {
  if (cacheLoaded) return;
  cacheLoaded = true;
  const raw = await webSecureCache.loadVaultSnapshotJson();
  if (!raw) return;
  try {
    const parsed = JSON.parse(raw) as { vault?: VaultPayload; syncMeta?: SyncMetaState };
    if (parsed.vault) {
      replaceWebVaultPayload(parsed.vault);
    }
    if (parsed.syncMeta) {
      webState.syncMeta = { ...webState.syncMeta, ...parsed.syncMeta };
    }
  } catch {
    // ignore corrupt cache
  }
}

export function clearWebInMemoryAndCache(): Promise<void> {
  webState.profiles.clear();
  webState.secrets.clear();
  webState.keys.clear();
  webState.knownHosts.clear();
  webState.syncMeta = {
    lastSyncedHash: null,
    lastSyncedCloudVersion: null,
    lastSyncedAtUtc: null,
    localSavedAtUtc: null,
    localSavedTzOffsetMinutes: null,
    localSavedTzName: null,
    localDirty: false,
  };
  return webSecureCache.clearAll();
}

export function listWebRecycleBin(): RecycleBinItem[] {
  pruneExpiredWebTombstones();
  const now = Date.now();
  const out: RecycleBinItem[] = [];
  for (const p of webState.profiles.values()) {
    if (p.deleted && !p.purged) {
      const delIso = p.deletedAt || p.updatedAt;
      const elapsed = Math.max(0, Math.floor((now - Date.parse(delIso || new Date().toISOString())) / 86400_000));
      const stage = elapsed <= 30 ? 'recycle_bin' : 'archive';
      out.push({
        kind: 'profile',
        id: p.id,
        name: p.name,
        detail: `${p.username}@${p.host}:${p.port}`,
        deletedAt: delIso,
        daysRemaining: Math.max(0, (stage === 'recycle_bin' ? 30 : 180) - elapsed),
        stage,
      });
    }
  }
  for (const k of webState.keys.values()) {
    if (k.deleted && !k.purged) {
      const delIso = k.deletedAt || k.updatedAt;
      const elapsed = Math.max(0, Math.floor((now - Date.parse(delIso || new Date().toISOString())) / 86400_000));
      const stage = elapsed <= 30 ? 'recycle_bin' : 'archive';
      out.push({
        kind: 'key',
        id: k.id,
        name: k.name,
        detail: k.keyType,
        deletedAt: delIso,
        daysRemaining: Math.max(0, (stage === 'recycle_bin' ? 30 : 180) - elapsed),
        stage,
      });
    }
  }
  return out.sort((a, b) => b.deletedAt.localeCompare(a.deletedAt));
}

export function exportWebVaultPayload(): VaultPayload {
  const { offsetMinutes, tzName } = currentTzInfo();
  const secretsObj: Record<string, WebSecret> = {};
  for (const [k, v] of webState.secrets.entries()) {
    const prof = webState.profiles.get(k);
    if (prof?.purged) continue;
    secretsObj[k] = { ...v };
  }
  return {
    schemaVersion: 1,
    exportedAt: new Date().toISOString(),
    savedAtUtc: webState.syncMeta.localSavedAtUtc || new Date().toISOString(),
    savedTzOffsetMinutes: webState.syncMeta.localSavedTzOffsetMinutes ?? offsetMinutes,
    savedTzName: webState.syncMeta.localSavedTzName ?? tzName,
    profiles: [...webState.profiles.values()],
    secrets: secretsObj,
    keys: [...webState.keys.values()],
    knownHosts: [...webState.knownHosts.values()],
    preferences: { ...webState.prefs },
  };
}

export function replaceWebVaultPayload(payload: VaultPayload): number {
  webState.profiles.clear();
  webState.secrets.clear();
  webState.keys.clear();
  let count = 0;
  for (const p of payload.profiles ?? []) {
    const purged = Boolean(p.purged);
    const deleted = Boolean(p.deleted) || purged;
    webState.profiles.set(p.id, { ...p, deleted, purged });
    if (!deleted && !purged) count++;
  }
  for (const [id, sec] of Object.entries(payload.secrets ?? {})) {
    const p = webState.profiles.get(id);
    if (p && !p.purged) {
      webState.secrets.set(id, { ...sec });
    }
  }
  for (const k of payload.keys ?? []) {
    const purged = Boolean(k.purged);
    const deleted = Boolean(k.deleted) || purged;
    webState.keys.set(k.id, {
      ...k,
      deleted,
      purged,
      privatePem: purged ? '' : k.privatePem,
      publicKey: purged ? '' : k.publicKey,
      passphrase: purged ? null : k.passphrase,
    });
    if (!deleted && !purged) count++;
  }
  for (const kh of payload.knownHosts ?? []) {
    const existing = webState.knownHosts.get(kh.hostKeyId);
    if (!existing || (kh.lastSeen ?? '') >= (existing.lastSeen ?? '')) {
      webState.knownHosts.set(kh.hostKeyId, kh);
    }
  }
  pruneExpiredWebTombstones();
  return count;
}

export function mergeWebVaultPayload(payload: VaultPayload): number {
  let count = 0;
  for (const p of payload.profiles ?? []) {
    const existing = webState.profiles.get(p.id);
    if (!existing || (p.updatedAt ?? '') >= (existing.updatedAt ?? '')) {
      const purged = Boolean(p.purged);
      const deleted = Boolean(p.deleted) || purged;
      webState.profiles.set(p.id, { ...p, deleted, purged });
      if (purged) webState.secrets.delete(p.id);
      if (!deleted && !purged) count++;
    }
  }
  for (const [id, sec] of Object.entries(payload.secrets ?? {})) {
    const prof = webState.profiles.get(id);
    if (prof && !prof.purged) {
      webState.secrets.set(id, { ...webState.secrets.get(id), ...sec });
    }
  }
  for (const k of payload.keys ?? []) {
    const existing = webState.keys.get(k.id);
    if (!existing || (k.updatedAt ?? '') >= (existing.updatedAt ?? '')) {
      const purged = Boolean(k.purged);
      const deleted = Boolean(k.deleted) || purged;
      webState.keys.set(k.id, {
        ...k,
        deleted,
        purged,
        privatePem: purged ? '' : k.privatePem,
        publicKey: purged ? '' : k.publicKey,
        passphrase: purged ? null : k.passphrase,
      });
      if (!deleted && !purged) count++;
    }
  }
  for (const kh of payload.knownHosts ?? []) {
    const existing = webState.knownHosts.get(kh.hostKeyId);
    if (!existing || (kh.lastSeen ?? '') >= (existing.lastSeen ?? '')) {
      webState.knownHosts.set(kh.hostKeyId, kh);
    }
  }
  if (payload.preferences) {
    webState.prefs = { ...webState.prefs, ...payload.preferences };
  }
  pruneExpiredWebTombstones();
  return count;
}
