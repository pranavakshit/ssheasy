export type AuthMethod = 'password' | 'private_key';
export type EnvTag = 'prod' | 'staging' | 'dev';
export type ThemeMode = 'system' | 'light' | 'dark';
export type RecoveryMode = 'easy_recovery' | 'zero_knowledge';
export type TunnelKind = 'local' | 'remote' | 'dynamic_socks5';

export interface ConnectionProfile {
  id: string;
  name: string;
  host: string;
  port: number;
  username: string;
  authMethod: AuthMethod;
  group: string;
  envTag: EnvTag;
  notes: string;
  jumpHostId: string | null;
  useSudoForOps: boolean;
  keyId: string | null;
  privateKeyPath: string;
  macAddress: string | null;
  keepXrdpRunning: boolean;
  lastConnected: string | null;
  updatedAt: string;
  deleted: boolean;
}

export interface ProfileDraft {
  profile: ConnectionProfile;
  password?: string;
  passphrase?: string;
}

export interface StoredKeyBlob {
  id: string;
  name: string;
  keyType: string;
  privatePem: string;
  publicKey: string;
  passphrase: string | null;
  updatedAt: string;
  deleted: boolean;
}

export interface StoredKeySummary {
  id: string;
  name: string;
  keyType: string;
  publicKey: string;
  hasPassphrase: boolean;
  fingerprint: string;
  warning?: string;
  updatedAt: string;
}

export interface KnownHostEntry {
  hostKeyId: string;
  keyType: string;
  fingerprintSha256: string;
  firstSeen: string;
  lastSeen: string;
}

export interface AppPreferences {
  themeMode: ThemeMode;
  scrollbackLines: number;
  monitorIntervalSecs: number;
  sftpPollSecs: number;
  clipboardClearSecs: number;
  syncServerUrl: string;
  biometricLockEnabled: boolean;
  flagSecureEnabled: boolean;
}

export interface HandshakeProgress {
  step: number;
  totalSteps: number;
  label: string;
  state: 'done' | 'active' | 'pending' | 'error';
  elapsedMs?: number | null;
}

export interface HostKeyPrompt {
  hostKeyId: string;
  keyType: string;
  fingerprintSha256: string;
  isMismatch: boolean;
  expectedFingerprint?: string;
}

export interface TestConnectResult {
  success: boolean;
  rttMs?: number;
  steps: HandshakeProgress[];
  error?: string;
  hostKeyPrompt?: HostKeyPrompt;
}

export interface OpenSessionResult {
  success: boolean;
  sessionId?: string | null;
  profileId: string;
  rttMs?: number | null;
  steps: HandshakeProgress[];
  error?: string | null;
  hostKeyPrompt?: HostKeyPrompt | null;
}

export interface DiagnosticsResult {
  host: string;
  port: number;
  tcpReachable: boolean;
  latencyMs?: number | null;
  sshBanner?: string | null;
  error?: string | null;
}

export interface TerminalTabSession {
  sessionId: string;
  profile: ConnectionProfile;
  rttMs?: number | null;
  connected: boolean;
  exitReason?: string;
}

export interface RemoteFileEntry {
  name: string;
  path: string;
  isDir: boolean;
  isSymlink: boolean;
  permissions: string;
  octalMode: string;
  size: number;
  modifiedEpoch: number;
}

export interface SftpListResult {
  resolvedPath: string;
  entries: RemoteFileEntry[];
}

export type NavSection =
  | 'hosts'
  | 'terminal'
  | 'sftp'
  | 'monitor'
  | 'containers'
  | 'tunnels'
  | 'snippets'
  | 'keys'
  | 'account'
  | 'settings';
