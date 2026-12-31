export type AuthMethod = 'password' | 'private_key';
export type CustomTagColor = 'aqua' | 'cyan' | 'blue' | 'indigo' | 'violet' | 'plum' | 'orchid' | 'pink';
export type EnvTag = 'none' | 'prod' | 'staging' | 'dev' | (string & {});
export const BUILTIN_ENV_TAGS = ['none', 'dev', 'staging', 'prod'] as const;
export const MAX_CUSTOM_ENV_TAGS = 8;

export interface CustomEnvTag {
  name: string;
  color: CustomTagColor;
}

export const CUSTOM_TAG_SWATCHES: Array<{
  id: CustomTagColor;
  label: string;
  dark: string;
  light: string;
}> = [
  { id: 'aqua', label: 'Aqua', dark: '#24C2B2', light: '#0B7A70' },
  { id: 'cyan', label: 'Cyan', dark: '#38C6F4', light: '#0A7396' },
  { id: 'blue', label: 'Blue', dark: '#58A6FF', light: '#0969DA' },
  { id: 'indigo', label: 'Indigo', dark: '#7B88FF', light: '#3D4CD6' },
  { id: 'violet', label: 'Violet', dark: '#A371F7', light: '#6E40C9' },
  { id: 'plum', label: 'Plum', dark: '#C366F5', light: '#872BC0' },
  { id: 'orchid', label: 'Orchid', dark: '#DF5FD9', light: '#9F259A' },
  { id: 'pink', label: 'Pink', dark: '#F05FA4', light: '#AD2268' },
];

export interface RemoteDesktopPrefs {
  protocol: 'auto' | 'rdp' | 'vnc';
  defaultViewer: 'builtin' | 'external';
  audio: boolean;
  mic: boolean;
  clipboard: boolean;
  driveShare: boolean;
  dynamicResize: boolean;
  multiMon: boolean;
  viewOnly: boolean;
  quality: 'best' | 'balanced' | 'low';
  keepScreenAwake: boolean;
  orientation: 'auto' | 'landscape' | 'portrait';
}

export interface RemoteDesktopProbe {
  osFamily: 'linux' | 'freebsd' | 'windows' | 'macos' | 'android';
  distro: string;
  protocol: 'rdp' | 'vnc' | 'unsupported';
  remotePort: number;
  ready: boolean;
  needsSudoPassword: boolean;
  message: string;
}

export interface RdpLaunchOptions {
  username?: string;
  dynamicResize?: boolean;
  clipboard?: boolean;
  audio?: boolean;
  mic?: boolean;
  drivePath?: string | null;
  multiMon?: boolean;
  quality?: 'best' | 'balanced' | 'low';
}

export interface VncBridgeInfo {
  bridgeId: string;
  wsUrl: string;
  token: string;
  localPort: number;
}

export interface LockCapabilities {
  platform: string;
  biometricsAvailable: boolean;
  nativePasskeyAvailable: boolean;
  label: string;
}

export interface LegalMeta {
  legalVersion: string;
  updatedAt: string;
  summaryBullets: string[];
  urls: { privacy: string; eula: string; tnc: string };
}

export interface RetentionRequest {
  id: string;
  kind: 'never_delete' | 'enable_auto_delete' | 'restore' | 'permanent_wipe';
  targetDays?: number | null;
  note: string;
  status: 'pending' | 'approved' | 'rejected' | 'completed';
  createdAt: string;
  resolvedAt?: string | null;
}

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
  remoteDesktop?: RemoteDesktopPrefs;
  lastConnected: string | null;
  updatedAt: string;
  deleted: boolean;
  deletedAt?: string | null;
  purged?: boolean;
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
  deletedAt?: string | null;
  purged?: boolean;
}

export interface RecycleBinItem {
  kind: 'profile' | 'key';
  id: string;
  name: string;
  detail: string;
  deletedAt: string;
  daysRemaining: number;
  stage?: 'recycle_bin' | 'archive';
}

export interface VaultSummaryInfo {
  hash: string;
  activeHosts: number;
  activeKeys: number;
  recycleBinCount: number;
  savedAtUtc?: string | null;
  savedTzOffsetMinutes?: number | null;
  savedTzName?: string | null;
}

export interface SyncMetaState {
  lastSyncedHash?: string | null;
  lastSyncedCloudVersion?: number | null;
  lastSyncedAtUtc?: string | null;
  localSavedAtUtc?: string | null;
  localSavedTzOffsetMinutes?: number | null;
  localSavedTzName?: string | null;
  localDirty: boolean;
}

export interface SyncStatusDto {
  hasSyncSecret: boolean;
  meta: SyncMetaState;
  localSummary: VaultSummaryInfo;
}

export interface CloudVaultPreview {
  payloadJson: string;
  summary: VaultSummaryInfo;
}

export interface SyncConflictState {
  cloudVersion: number;
  localSummary: VaultSummaryInfo;
  cloudSummary: VaultSummaryInfo;
  cloudPayloadJson: string;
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
  appLockTimeoutSecs?: number;
  autoDisconnectMins?: number;
  flagSecureEnabled: boolean;
  customEnvTags?: CustomEnvTag[];
  remoteDesktopDefaults?: RemoteDesktopPrefs;
  acceptedLegalVersion?: string | null;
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
  tabId: string;
  sessionId: string;
  profile: ConnectionProfile;
  rttMs?: number | null;
  connected: boolean;
  exitReason?: string;
  reconnecting?: boolean;
  reconnectAttempt?: number;
  reconnectNextInSecs?: number;
  reconnectExhausted?: boolean;
  reconnectCancelled?: boolean;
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

export interface CpuSnapshot {
  totalPercent: number;
  perCorePercent: number[];
  load1m: number;
  load5m: number;
  load15m: number;
}

export interface MemorySnapshot {
  totalBytes: number;
  usedBytes: number;
  cachedBytes: number;
  buffersBytes: number;
  availableBytes: number;
  swapTotalBytes: number;
  swapUsedBytes: number;
}

export interface DiskMount {
  filesystem: string;
  mountPoint: string;
  totalBytes: number;
  usedBytes: number;
  availBytes: number;
  percent: number;
}

export interface NetInterfaceStat {
  name: string;
  rxBytes: number;
  txBytes: number;
  rxBytesPerSec: number;
  txBytesPerSec: number;
}

export interface ListeningPort {
  proto: string;
  localAddr: string;
  port: number;
  process: string;
}

export interface GpuStat {
  name: string;
  utilizationPercent: number;
  vramUsedMb: number;
  vramTotalMb: number;
  tempC: number;
  powerWatts: number;
}

export interface MonitorSnapshot {
  osName: string;
  kernel: string;
  uptime: string;
  users: number;
  cpu: CpuSnapshot;
  memory: MemorySnapshot;
  disks: DiskMount[];
  net: NetInterfaceStat[];
  listeningPorts: ListeningPort[];
  gpus: GpuStat[];
  arch?: string;
  loggedUsersDetail?: string;
}

export interface ProcessInfo {
  pid: number;
  user: string;
  cpuPercent: number;
  memPercent: number;
  command: string;
}

export interface SystemdUnit {
  unit: string;
  loadState: string;
  activeState: string;
  subState: string;
  description: string;
}

export interface SecurityPosture {
  permitRootLogin: string;
  passwordAuthentication: string;
  ufwStatus: string;
  fail2banStatus: string;
  pendingUpdates: number;
  recentFailedLogins: number;
}

export interface ContainerInfo {
  id: string;
  name: string;
  image: string;
  state: string;
  status: string;
  ports: string;
  composeProject?: string | null;
  cpuPercent?: string | null;
  memUsage?: string | null;
}

export interface ContainerListResult {
  runtime: string;
  containers: ContainerInfo[];
  error?: string | null;
}

export interface TunnelConfig {
  id: string;
  profileId: string;
  name: string;
  kind: TunnelKind;
  bindHost: string;
  localPort: number;
  remoteHost: string;
  remotePort: number;
  autoStart: boolean;
  active?: boolean;
}

export interface Snippet {
  id: string;
  title: string;
  group: string;
  command: string;
}

export interface DataDirStatus {
  isPortable: boolean;
  configured: boolean;
  dataDir: string | null;
  defaultDir: string;
  markerPath?: string | null;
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
