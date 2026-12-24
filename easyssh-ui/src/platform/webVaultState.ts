import type {
  AppPreferences,
  ConnectionProfile,
  KnownHostEntry,
  StoredKeyBlob,
} from './types';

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
  syncServerUrl:
    typeof window !== 'undefined' && window.location.protocol.startsWith('http')
      ? window.location.origin
      : 'https://easyssh.pranavakshit.in',
  biometricLockEnabled: false,
  flagSecureEnabled: true,
};

// In-memory Web client state (never writes plaintext secrets to localStorage/IndexedDB).
export const webState = {
  profiles: new Map<string, ConnectionProfile>(),
  secrets: new Map<string, WebSecret>(),
  keys: new Map<string, WebKeyRecord>(),
  knownHosts: new Map<string, KnownHostEntry>(),
  prefs: { ...DEFAULT_PREFS } as AppPreferences,
};

export function exportWebVaultPayload(): VaultPayload {
  const secretsObj: Record<string, WebSecret> = {};
  for (const [k, v] of webState.secrets.entries()) {
    secretsObj[k] = { ...v };
  }
  return {
    schemaVersion: 1,
    exportedAt: new Date().toISOString(),
    profiles: [...webState.profiles.values()],
    secrets: secretsObj,
    keys: [...webState.keys.values()],
    knownHosts: [...webState.knownHosts.values()],
    preferences: { ...webState.prefs },
  };
}

export function mergeWebVaultPayload(payload: VaultPayload) {
  for (const p of payload.profiles ?? []) {
    const existing = webState.profiles.get(p.id);
    if (!existing || (p.updatedAt ?? '') >= (existing.updatedAt ?? '')) {
      if (p.deleted) {
        webState.profiles.delete(p.id);
        webState.secrets.delete(p.id);
      } else {
        webState.profiles.set(p.id, p);
      }
    }
  }
  for (const [id, sec] of Object.entries(payload.secrets ?? {})) {
    if (webState.profiles.has(id)) {
      webState.secrets.set(id, { ...webState.secrets.get(id), ...sec });
    }
  }
  for (const k of payload.keys ?? []) {
    const existing = webState.keys.get(k.id);
    if (!existing || (k.updatedAt ?? '') >= (existing.updatedAt ?? '')) {
      if (k.deleted) {
        webState.keys.delete(k.id);
      } else {
        webState.keys.set(k.id, k);
      }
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
}
