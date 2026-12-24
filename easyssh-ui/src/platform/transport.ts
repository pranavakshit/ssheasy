import {
  detectWeakKeyWarning,
  generateEd25519KeyPair,
  sha256FingerprintFromOpenSshPub,
} from './sshKeygen';
import type {
  AppPreferences,
  ConnectionProfile,
  KnownHostEntry,
  ProfileDraft,
  StoredKeyBlob,
  StoredKeySummary,
  TestConnectResult,
  ThemeMode,
} from './types';

export interface EasySshTransport {
  readonly isDesktop: boolean;
  listProfiles(): Promise<ConnectionProfile[]>;
  saveProfile(draft: ProfileDraft): Promise<ConnectionProfile>;
  deleteProfile(id: string): Promise<void>;
  listKeys(): Promise<StoredKeySummary[]>;
  generateEd25519Key(name: string, passphrase?: string): Promise<StoredKeySummary>;
  importKey(name: string, privatePem: string, publicKey: string, passphrase?: string): Promise<StoredKeySummary>;
  deleteKey(id: string): Promise<void>;
  deployPublicKey(keyId: string, profileId: string, passwordOverride?: string): Promise<string>;
  importSshConfig(rawText?: string): Promise<ConnectionProfile[]>;
  listKnownHosts(): Promise<KnownHostEntry[]>;
  removeKnownHost(hostKeyId: string): Promise<void>;
  getPreferences(): Promise<AppPreferences>;
  savePreferences(prefs: AppPreferences): Promise<AppPreferences>;
  setWindowTheme(mode: ThemeMode): Promise<void>;
  testConnect(profileId: string, trustHostKey?: boolean): Promise<TestConnectResult>;
  pickLocalFile?(title: string): Promise<string | null>;
}

interface TauriInternals {
  invoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T>;
}

declare global {
  interface Window {
    __TAURI_INTERNALS__?: TauriInternals;
  }
}

export function isTauriRuntime(): boolean {
  return typeof window !== 'undefined' && typeof window.__TAURI_INTERNALS__?.invoke === 'function';
}

function createTauriTransport(): EasySshTransport {
  const invoke = <T,>(cmd: string, args?: Record<string, unknown>) =>
    window.__TAURI_INTERNALS__!.invoke<T>(cmd, args);

  return {
    isDesktop: true,
    listProfiles: () => invoke('list_profiles'),
    saveProfile: (draft) => invoke('save_profile', { draft }),
    deleteProfile: (id) => invoke('delete_profile', { id }),
    listKeys: () => invoke('list_keys'),
    generateEd25519Key: (name, passphrase) =>
      invoke('generate_ed25519_key', { name, passphrase: passphrase || null }),
    importKey: (name, privatePem, publicKey, passphrase) =>
      invoke('import_key', {
        name,
        privatePem,
        publicKey,
        passphrase: passphrase || null,
      }),
    deleteKey: (id) => invoke('delete_key', { id }),
    deployPublicKey: (keyId, profileId, passwordOverride) =>
      invoke('deploy_public_key', {
        keyId,
        profileId,
        passwordOverride: passwordOverride || null,
      }),
    importSshConfig: (rawText) =>
      invoke('import_ssh_config', { rawText: rawText ?? null }),
    listKnownHosts: () => invoke('list_known_hosts'),
    removeKnownHost: (hostKeyId) => invoke('remove_known_host', { hostKeyId }),
    getPreferences: () => invoke('get_preferences'),
    savePreferences: (prefs) => invoke('save_preferences', { prefs }),
    setWindowTheme: (mode) => invoke('set_window_theme', { mode }),
    testConnect: (profileId, trustHostKey = false) =>
      invoke('test_connect', { profileId, trustHostKey }),
  };
}

/**
 * Pure client-side SSH config parser matching `easyssh-core::parsers::parse_ssh_config`
 * for the Web app when importing a user-picked `~/.ssh/config` file locally.
 */
function parseSshConfigLocal(raw: string): ConnectionProfile[] {
  const results: ConnectionProfile[] = [];
  let current: Partial<ConnectionProfile> | null = null;
  const now = new Date().toISOString();

  const flush = () => {
    if (current?.name && current.host && current.name !== '*' && !current.name.includes('*')) {
      results.push({
        id: crypto.randomUUID(),
        name: current.name,
        host: current.host,
        port: current.port ?? 22,
        username: current.username || 'root',
        authMethod: current.privateKeyPath ? 'private_key' : 'private_key',
        group: 'Imported',
        envTag: 'dev',
        notes: 'Imported from SSH config',
        jumpHostId: null,
        useSudoForOps: false,
        keyId: null,
        privateKeyPath: current.privateKeyPath || '',
        macAddress: null,
        keepXrdpRunning: false,
        lastConnected: null,
        updatedAt: now,
        deleted: false,
      });
    }
    current = null;
  };

  for (const rawLine of raw.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const match = line.match(/^(\S+)\s+(.+)$/);
    if (!match) continue;
    const key = match[1].toLowerCase();
    const val = match[2].trim();
    if (key === 'host') {
      flush();
      current = { name: val.split(/\s+/)[0], host: val.split(/\s+/)[0] };
    } else if (current) {
      if (key === 'hostname') current.host = val;
      else if (key === 'user') current.username = val;
      else if (key === 'port') current.port = Number(val) || 22;
      else if (key === 'identityfile') current.privateKeyPath = val;
    }
  }
  flush();
  return results;
}

const DEFAULT_PREFS: AppPreferences = {
  themeMode: 'system',
  scrollbackLines: 10000,
  monitorIntervalSecs: 2,
  sftpPollSecs: 3,
  clipboardClearSecs: 30,
  syncServerUrl: 'https://easyssh.pranavakshit.in',
  biometricLockEnabled: false,
  flagSecureEnabled: true,
};

/**
 * Web runtime transport (strictly in-memory vault for keys/secrets; zero Web Storage egress!).
 * Connects to authenticated `easyssh-server` `/v1/*` and `/ws/ssh` relay once Phase 7 is live.
 */
function createWebTransport(): EasySshTransport {
  const profiles = new Map<string, ConnectionProfile>();
  const keys = new Map<string, StoredKeyBlob & { fingerprint: string; warning?: string }>();
  const knownHosts = new Map<string, KnownHostEntry>();
  let prefs: AppPreferences = { ...DEFAULT_PREFS };

  return {
    isDesktop: false,
    async listProfiles() {
      return [...profiles.values()]
        .filter((p) => !p.deleted)
        .sort((a, b) => (b.lastConnected || '').localeCompare(a.lastConnected || ''));
    },
    async saveProfile(draft) {
      const saved: ConnectionProfile = {
        ...draft.profile,
        id: draft.profile.id || crypto.randomUUID(),
        updatedAt: new Date().toISOString(),
        deleted: false,
      };
      // Passwords/passphrases are held strictly in volatile memory on Web (never written to localStorage).
      profiles.set(saved.id, saved);
      return saved;
    },
    async deleteProfile(id) {
      profiles.delete(id);
    },
    async listKeys() {
      return [...keys.values()].map((k) => ({
        id: k.id,
        name: k.name,
        keyType: k.keyType,
        publicKey: k.publicKey,
        hasPassphrase: Boolean(k.passphrase),
        fingerprint: k.fingerprint,
        warning: k.warning,
        updatedAt: k.updatedAt,
      }));
    },
    async generateEd25519Key(name, passphrase) {
      const kp = await generateEd25519KeyPair(name);
      const id = crypto.randomUUID();
      const now = new Date().toISOString();
      keys.set(id, {
        id,
        name,
        keyType: 'ssh-ed25519',
        privatePem: kp.privatePem,
        publicKey: kp.publicKey,
        passphrase: passphrase || null,
        updatedAt: now,
        deleted: false,
        fingerprint: kp.fingerprint,
      });
      return {
        id,
        name,
        keyType: 'ssh-ed25519',
        publicKey: kp.publicKey,
        hasPassphrase: Boolean(passphrase),
        fingerprint: kp.fingerprint,
        updatedAt: now,
      };
    },
    async importKey(name, privatePem, publicKey, passphrase) {
      const id = crypto.randomUUID();
      const now = new Date().toISOString();
      const fp = publicKey.trim()
        ? await sha256FingerprintFromOpenSshPub(publicKey)
        : 'SHA256:imported';
      const warning = detectWeakKeyWarning(publicKey + '\n' + privatePem);
      const keyType = publicKey.trim().split(/\s+/)[0] || 'ssh-key';
      keys.set(id, {
        id,
        name,
        keyType,
        privatePem,
        publicKey,
        passphrase: passphrase || null,
        updatedAt: now,
        deleted: false,
        fingerprint: fp,
        warning,
      });
      return {
        id,
        name,
        keyType,
        publicKey,
        hasPassphrase: Boolean(passphrase),
        fingerprint: fp,
        warning,
        updatedAt: now,
      };
    },
    async deleteKey(id) {
      keys.delete(id);
    },
    async deployPublicKey() {
      throw new Error('Live SSH relay connects when easyssh-server is deployed (Phase 7). Copy the public key manually or use EasySSH Desktop.');
    },
    async importSshConfig(rawText) {
      if (!rawText) return [];
      const parsed = parseSshConfigLocal(rawText);
      for (const p of parsed) profiles.set(p.id, p);
      return parsed;
    },
    async listKnownHosts() {
      return [...knownHosts.values()];
    },
    async removeKnownHost(hostKeyId) {
      knownHosts.delete(hostKeyId);
    },
    async getPreferences() {
      return { ...prefs };
    },
    async savePreferences(next) {
      prefs = { ...next };
      return { ...prefs };
    },
    async setWindowTheme() {
      // handled via <meta name="color-scheme"> in browser
    },
    async testConnect(profileId) {
      const p = profiles.get(profileId);
      return {
        success: false,
        steps: [
          { step: 1, totalSteps: 4, label: `Relay handshake (${p?.host ?? 'host'}:${p?.port ?? 22})`, state: 'error' },
          { step: 2, totalSteps: 4, label: 'Verify host key (TOFU)', state: 'pending' },
          { step: 3, totalSteps: 4, label: 'Authenticate session', state: 'pending' },
          { step: 4, totalSteps: 4, label: 'Open SFTP & PTY subsystem', state: 'pending' },
        ],
        error: 'Web SSH relay (/ws/ssh) will go live in Phase 7 on easyssh.pranavakshit.in. Use EasySSH Desktop for direct TCP SSH today.',
      };
    },
  };
}

let singleton: EasySshTransport | null = null;
export function getTransport(): EasySshTransport {
  if (!singleton) {
    singleton = isTauriRuntime() ? createTauriTransport() : createWebTransport();
  }
  return singleton;
}
