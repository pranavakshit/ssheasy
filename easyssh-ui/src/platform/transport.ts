import {
  detectWeakKeyWarning,
  generateEd25519KeyPair,
  sha256FingerprintFromOpenSshPub,
} from './sshKeygen';
import type {
  AppPreferences,
  ConnectionProfile,
  ContainerListResult,
  DataDirStatus,
  DiagnosticsResult,
  KnownHostEntry,
  MonitorSnapshot,
  OpenSessionResult,
  ProcessInfo,
  ProfileDraft,
  SecurityPosture,
  SftpListResult,
  StoredKeyBlob,
  StoredKeySummary,
  SystemdUnit,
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
  openSession(profileId: string, cols: number, rows: number, trustHostKey?: boolean): Promise<OpenSessionResult>;
  terminalWrite(sessionId: string, data: string): Promise<void>;
  terminalResize(sessionId: string, cols: number, rows: number): Promise<void>;
  closeSession(sessionId: string): Promise<void>;
  onTerminalData(cb: (sessionId: string, data: string) => void): Promise<() => void>;
  onTerminalExit(cb: (sessionId: string, reason: string) => void): Promise<() => void>;
  diagnoseHost(host: string, port: number): Promise<DiagnosticsResult>;
  sendWol(macAddress: string, broadcastIp?: string): Promise<string>;
  getDataDirStatus(): Promise<DataDirStatus>;
  pickDataDir(): Promise<string | null>;
  configureDataDir(path: string): Promise<DataDirStatus>;
  saveTranscript(filename: string, content: string): Promise<string>;
  sftpList(sessionId: string, path: string): Promise<SftpListResult>;
  sftpReadText(sessionId: string, path: string): Promise<string>;
  sftpWriteText(sessionId: string, path: string, content: string): Promise<void>;
  sftpMkdir(sessionId: string, path: string): Promise<void>;
  sftpRename(sessionId: string, oldPath: string, newPath: string): Promise<void>;
  sftpDelete(sessionId: string, path: string, isDir: boolean, recursive: boolean): Promise<void>;
  sftpChmod(sessionId: string, path: string, octalMode: string): Promise<void>;
  sftpUploadBytes(sessionId: string, remotePath: string, bytesB64: string): Promise<number>;
  sftpDownloadBytes(sessionId: string, remotePath: string): Promise<string>;
  monitorSnapshot(sessionId: string): Promise<MonitorSnapshot>;
  opsListProcesses(sessionId: string): Promise<ProcessInfo[]>;
  opsKillProcess(sessionId: string, pid: number, signal: 'SIGTERM' | 'SIGKILL', useSudo: boolean): Promise<void>;
  opsListSystemd(sessionId: string): Promise<SystemdUnit[]>;
  opsSystemdAction(sessionId: string, unit: string, action: 'start' | 'stop' | 'restart', useSudo: boolean): Promise<void>;
  opsFetchJournal(sessionId: string, unit: string, lines: number, useSudo: boolean): Promise<string>;
  opsSecurityPosture(sessionId: string): Promise<SecurityPosture>;
  dockerList(sessionId: string, useSudo: boolean): Promise<ContainerListResult>;
  dockerAction(sessionId: string, runtime: string, containerId: string, action: 'start' | 'stop' | 'restart' | 'pause' | 'unpause' | 'rm', useSudo: boolean): Promise<void>;
  dockerLogs(sessionId: string, runtime: string, containerId: string, tail: number, useSudo: boolean): Promise<string>;
  dockerInspect(sessionId: string, runtime: string, containerId: string, useSudo: boolean): Promise<string>;
  dockerImagesVolumes(sessionId: string, runtime: string, useSudo: boolean): Promise<[string, string]>;
  dockerPruneImages(sessionId: string, runtime: string, useSudo: boolean): Promise<string>;
  dockerComposeAction(sessionId: string, project: string, action: 'up' | 'restart' | 'down', useSudo: boolean): Promise<string>;
  opsPowerAction(sessionId: string, action: 'reboot' | 'shutdown', useSudo: boolean): Promise<string>;
  opsXrdpStatus(sessionId: string): Promise<string>;
  opsExecRaw(sessionId: string, command: string): Promise<string>;
  startLocalTunnel(sessionId: string, bindHost: string, localPort: number, remoteHost: string, remotePort: number): Promise<{ tunnelId: string; localPort: number; remoteHost: string; remotePort: number }>;
  stopLocalTunnel(tunnelId: string): Promise<void>;
  listActiveTunnels(): Promise<Array<{ tunnelId: string; sessionId: string; bindAddr: string; localPort: number; remoteHost: string; remotePort: number }>>;
  launchMstsc(localPort: number): Promise<void>;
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
      invoke('import_key', { name, privatePem, publicKey, passphrase: passphrase || null }),
    deleteKey: (id) => invoke('delete_key', { id }),
    deployPublicKey: (keyId, profileId, passwordOverride) =>
      invoke('deploy_public_key', { keyId, profileId, passwordOverride: passwordOverride || null }),
    importSshConfig: (rawText) => invoke('import_ssh_config', { rawText: rawText ?? null }),
    listKnownHosts: () => invoke('list_known_hosts'),
    removeKnownHost: (hostKeyId) => invoke('remove_known_host', { hostKeyId }),
    getPreferences: () => invoke('get_preferences'),
    savePreferences: (prefs) => invoke('save_preferences', { prefs }),
    setWindowTheme: (mode) => invoke('set_window_theme', { mode }),
    testConnect: (profileId, trustHostKey = false) =>
      invoke('test_connect', { profileId, trustHostKey }),
    openSession: (profileId, cols, rows, trustHostKey = false) =>
      invoke('open_session', { profileId, cols, rows, trustHostKey }),
    terminalWrite: (sessionId, data) => invoke('terminal_write', { sessionId, data }),
    terminalResize: (sessionId, cols, rows) => invoke('terminal_resize', { sessionId, cols, rows }),
    closeSession: (sessionId) => invoke('close_session', { sessionId }),
    onTerminalData: async (cb) => {
      const { listen } = await import('@tauri-apps/api/event');
      return listen<{ sessionId: string; data: string }>('terminal-data', (ev) => {
        cb(ev.payload.sessionId, ev.payload.data);
      });
    },
    onTerminalExit: async (cb) => {
      const { listen } = await import('@tauri-apps/api/event');
      return listen<{ sessionId: string; reason: string }>('terminal-exit', (ev) => {
        cb(ev.payload.sessionId, ev.payload.reason);
      });
    },
    diagnoseHost: (host, port) => invoke('diagnose_host', { host, port }),
    sendWol: (macAddress, broadcastIp) =>
      invoke('send_wol', { macAddress, broadcastIp: broadcastIp || null }),
    getDataDirStatus: () => invoke('get_data_dir_status'),
    pickDataDir: () => invoke('pick_data_dir'),
    configureDataDir: (path) => invoke('configure_data_dir', { path }),
    saveTranscript: (filename, content) => invoke('save_transcript', { filename, content }),
    sftpList: (sessionId, path) => invoke('sftp_list', { sessionId, path }),
    sftpReadText: (sessionId, path) => invoke('sftp_read_text', { sessionId, path }),
    sftpWriteText: (sessionId, path, content) => invoke('sftp_write_text', { sessionId, path, content }),
    sftpMkdir: (sessionId, path) => invoke('sftp_mkdir', { sessionId, path }),
    sftpRename: (sessionId, oldPath, newPath) => invoke('sftp_rename', { sessionId, oldPath, newPath }),
    sftpDelete: (sessionId, path, isDir, recursive) => invoke('sftp_delete', { sessionId, path, isDir, recursive }),
    sftpChmod: (sessionId, path, octalMode) => invoke('sftp_chmod', { sessionId, path, octalMode }),
    sftpUploadBytes: (sessionId, remotePath, bytesB64) => invoke('sftp_upload_bytes', { sessionId, remotePath, bytesB64 }),
    sftpDownloadBytes: (sessionId, remotePath) => invoke('sftp_download_bytes', { sessionId, remotePath }),
    monitorSnapshot: (sessionId) => invoke('monitor_snapshot', { sessionId }),
    opsListProcesses: (sessionId) => invoke('ops_list_processes', { sessionId }),
    opsKillProcess: (sessionId, pid, signal, useSudo) => invoke('ops_kill_process', { sessionId, pid, signal, useSudo }),
    opsListSystemd: (sessionId) => invoke('ops_list_systemd', { sessionId }),
    opsSystemdAction: (sessionId, unit, action, useSudo) => invoke('ops_systemd_action', { sessionId, unit, action, useSudo }),
    opsFetchJournal: (sessionId, unit, lines, useSudo) => invoke('ops_fetch_journal', { sessionId, unit, lines, useSudo }),
    opsSecurityPosture: (sessionId) => invoke('ops_security_posture', { sessionId }),
    dockerList: (sessionId, useSudo) => invoke('docker_list', { sessionId, useSudo }),
    dockerAction: (sessionId, runtime, containerId, action, useSudo) => invoke('docker_action', { sessionId, runtime, containerId, action, useSudo }),
    dockerLogs: (sessionId, runtime, containerId, tail, useSudo) => invoke('docker_logs', { sessionId, runtime, containerId, tail, useSudo }),
    dockerInspect: (sessionId, runtime, containerId, useSudo) => invoke('docker_inspect', { sessionId, runtime, containerId, useSudo }),
    dockerImagesVolumes: (sessionId, runtime, useSudo) => invoke('docker_images_volumes', { sessionId, runtime, useSudo }),
    dockerPruneImages: (sessionId, runtime, useSudo) => invoke('docker_prune_images', { sessionId, runtime, useSudo }),
    dockerComposeAction: (sessionId, project, action, useSudo) => invoke('docker_compose_action', { sessionId, project, action, useSudo }),
    opsPowerAction: (sessionId, action, useSudo) => invoke('ops_power_action', { sessionId, action, useSudo }),
    opsXrdpStatus: (sessionId) => invoke('ops_xrdp_status', { sessionId }),
    opsExecRaw: (sessionId, command) => invoke('ops_exec_raw', { sessionId, command }),
    startLocalTunnel: (sessionId, bindHost, localPort, remoteHost, remotePort) =>
      invoke('start_local_tunnel', { sessionId, bindHost, localPort, remoteHost, remotePort }),
    stopLocalTunnel: (tunnelId) => invoke('stop_local_tunnel', { tunnelId }),
    listActiveTunnels: () => invoke('list_active_tunnels'),
    launchMstsc: (localPort) => invoke('launch_mstsc', { localPort }),
  };
}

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
        authMethod: 'private_key',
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
      throw new Error('Live SSH relay connects once easyssh-server is deployed (Phase 7).');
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
    async setWindowTheme() {},
    async testConnect(profileId) {
      const p = profiles.get(profileId);
      return {
        success: false,
        steps: [
          { step: 1, totalSteps: 4, label: `Relay handshake (${p?.host ?? 'host'}:${p?.port ?? 22})`, state: 'error' },
          { step: 2, totalSteps: 4, label: 'Verify host key (TOFU)', state: 'pending' },
          { step: 3, totalSteps: 4, label: 'Authenticate session', state: 'pending' },
          { step: 4, totalSteps: 4, label: 'Allocate xterm-256color PTY', state: 'pending' },
        ],
        error: 'Web SSH relay (/ws/ssh) goes live in Phase 7 on easyssh.pranavakshit.in.',
      };
    },
    async openSession(profileId) {
      const p = profiles.get(profileId);
      return {
        success: false,
        profileId,
        steps: [
          { step: 1, totalSteps: 4, label: `Relay handshake (${p?.host ?? 'host'}:${p?.port ?? 22})`, state: 'error' },
        ],
        error: 'Web SSH relay (/ws/ssh) goes live in Phase 7 on easyssh.pranavakshit.in.',
      };
    },
    async terminalWrite() {},
    async terminalResize() {},
    async closeSession() {},
    async onTerminalData() {
      return () => {};
    },
    async onTerminalExit() {
      return () => {};
    },
    async diagnoseHost(host, port) {
      return {
        host,
        port,
        tcpReachable: false,
        error: 'Direct TCP diagnostics require EasySSH Desktop or the Phase 7 relay.',
      };
    },
    async sendWol() {
      throw new Error('Wake-on-LAN requires local UDP broadcast (use EasySSH Desktop or Android).');
    },
    async getDataDirStatus() {
      return {
        isPortable: false,
        configured: true,
        dataDir: null,
        defaultDir: '',
      };
    },
    async pickDataDir() {
      return null;
    },
    async configureDataDir(path) {
      return { isPortable: false, configured: true, dataDir: path, defaultDir: path };
    },
    async saveTranscript(filename, content) {
      const blob = new Blob([content], { type: 'text/plain;charset=utf-8' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      a.click();
      URL.revokeObjectURL(url);
      return filename;
    },
    async sftpList() {
      throw new Error('SFTP relay goes live in Phase 7 on easyssh.pranavakshit.in.');
    },
    async sftpReadText() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async sftpWriteText() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async sftpMkdir() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async sftpRename() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async sftpDelete() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async sftpChmod() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async sftpUploadBytes() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async sftpDownloadBytes() {
      throw new Error('SFTP relay goes live in Phase 7.');
    },
    async monitorSnapshot() {
      throw new Error('Monitoring relay goes live in Phase 7.');
    },
    async opsListProcesses() {
      throw new Error('Ops relay goes live in Phase 7.');
    },
    async opsKillProcess() {
      throw new Error('Ops relay goes live in Phase 7.');
    },
    async opsListSystemd() {
      throw new Error('Ops relay goes live in Phase 7.');
    },
    async opsSystemdAction() {
      throw new Error('Ops relay goes live in Phase 7.');
    },
    async opsFetchJournal() {
      throw new Error('Ops relay goes live in Phase 7.');
    },
    async opsSecurityPosture() {
      throw new Error('Ops relay goes live in Phase 7.');
    },
    async dockerList() {
      throw new Error('Docker relay goes live in Phase 7.');
    },
    async dockerAction() {
      throw new Error('Docker relay goes live in Phase 7.');
    },
    async dockerLogs() {
      throw new Error('Docker relay goes live in Phase 7.');
    },
    async dockerInspect() {
      throw new Error('Docker relay goes live in Phase 7.');
    },
    async dockerImagesVolumes() {
      throw new Error('Docker relay goes live in Phase 7.');
    },
    async dockerPruneImages() {
      throw new Error('Docker relay goes live in Phase 7.');
    },
    async dockerComposeAction() {
      throw new Error('Docker relay goes live in Phase 7.');
    },
    async opsPowerAction() {
      throw new Error('Power relay goes live in Phase 7.');
    },
    async opsXrdpStatus() {
      throw new Error('XRDP relay goes live in Phase 7.');
    },
    async opsExecRaw() {
      throw new Error('Exec relay goes live in Phase 7.');
    },
    async startLocalTunnel() {
      throw new Error('Browsers cannot bind local TCP sockets — copy the OpenSSH command shown or use EasySSH Desktop/Android.');
    },
    async stopLocalTunnel() {},
    async listActiveTunnels() {
      return [];
    },
    async launchMstsc() {
      throw new Error('Download the .rdp file on Web or use EasySSH Desktop to launch mstsc.exe.');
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
