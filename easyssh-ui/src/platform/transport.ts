import { apiFetch, buildApiBase, buildWsRelayUrl, getAccessToken } from './authStore';
import {
  buildMonitorScript,
  buildSecurityPostureScript,
  mergeDockerStats,
  opsCmd,
  parseDockerPsJson,
  parseMonitorSnapshot,
  parsePsAux,
  parseSecurityPosture,
  parseSystemctlUnits,
  shellQuote,
  validateContainerId,
  validatePid,
  validateSystemdUnit,
  type MonitorDeltaState,
} from './opsCommands';
import {
  detectWeakKeyWarning,
  generateEd25519KeyPair,
  sha256FingerprintFromOpenSshPub,
} from './sshKeygen';
import type {
  AppPreferences,
  CloudVaultPreview,
  ConnectionProfile,
  ContainerListResult,
  DataDirStatus,
  DiagnosticsResult,
  HandshakeProgress,
  KnownHostEntry,
  LockCapabilities,
  MonitorSnapshot,
  OpenSessionResult,
  ProcessInfo,
  ProfileDraft,
  RdpLaunchOptions,
  RecycleBinItem,
  RemoteDesktopProbe,
  SecurityPosture,
  SftpListResult,
  StoredKeySummary,
  SyncStatusDto,
  SystemdUnit,
  TestConnectResult,
  ThemeMode,
  VncBridgeInfo,
} from './types';
import {
  clearWebInMemoryAndCache,
  currentTzInfo,
  exportWebVaultPayload,
  flushWebSecureCache,
  hydrateWebSecureCacheOnce,
  listWebRecycleBin,
  mergeWebVaultPayload,
  pruneExpiredWebTombstones,
  replaceWebVaultPayload,
  touchWebLocalChange,
  webState,
  type VaultPayload,
} from './webVaultState';
import { webSecureCache } from './webSecureCache';
import {
  buildCloudVaultPush,
  decryptCloudVaultPull,
  exportEncryptedBackup,
  generateRecoveryKey,
  importEncryptedBackup,
  summarizeVaultJson,
  type BackupFileEnvelope,
  type CloudVaultPushBody,
} from './vaultCrypto';

export interface EasySshTransport {
  readonly isDesktop: boolean;
  listProfiles(): Promise<ConnectionProfile[]>;
  saveProfile(draft: ProfileDraft): Promise<ConnectionProfile>;
  deleteProfile(id: string): Promise<void>;
  restoreProfile(id: string): Promise<void>;
  purgeProfile(id: string): Promise<void>;
  listKeys(): Promise<StoredKeySummary[]>;
  generateEd25519Key(name: string, passphrase?: string): Promise<StoredKeySummary>;
  importKey(name: string, privatePem: string, publicKey: string, passphrase?: string): Promise<StoredKeySummary>;
  deleteKey(id: string): Promise<void>;
  restoreKey(id: string): Promise<void>;
  purgeKey(id: string): Promise<void>;
  listRecycleBin(): Promise<RecycleBinItem[]>;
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
  rdProbe(sessionId: string): Promise<RemoteDesktopProbe>;
  rdRunSetup(sessionId: string, osFamily: string): Promise<string>;
  rdLaunchClient(localPort: number, opts: RdpLaunchOptions): Promise<string>;
  vncStartBridge(localPort: number): Promise<VncBridgeInfo>;
  vncStopBridge(bridgeId: string): Promise<void>;
  stopTunnelsForSession(sessionId: string): Promise<void>;
  pickShareFolder(): Promise<string | null>;
  addCustomEnvTag(name: string, color: string): Promise<AppPreferences>;
  deleteCustomEnvTag(name: string): Promise<[AppPreferences, number]>;
  appLockCapabilities(): Promise<LockCapabilities>;
  appLockVerifyOs(reason: string): Promise<boolean>;
  vaultGenerateRecoveryKey(): Promise<string>;
  vaultExportBackupFile(password: string): Promise<string>;
  vaultImportBackupFile(password: string, envelopeJson?: string): Promise<number>;
  vaultPrepareCloudPush(
    email: string,
    password: string,
    expectedVersion: number,
    recoveryMode: 'easy_recovery' | 'zero_knowledge',
  ): Promise<CloudVaultPushBody>;
  vaultApplyCloudPull(
    vaultDto: {
      ciphertextB64: string;
      nonceB64: string;
      kdfSaltB64: string;
      clientWrappedDekB64: string;
    },
    email: string,
    password: string,
  ): Promise<number>;
  syncGetStatus(): Promise<SyncStatusDto>;
  syncGetSecret(): Promise<string | null>;
  syncSetSecret(secret: string | null): Promise<void>;
  syncDecryptCloudPreview(
    vaultDto: {
      ciphertextB64: string;
      nonceB64: string;
      kdfSaltB64: string;
      clientWrappedDekB64: string;
      updatedAt?: string;
    },
    email: string,
    password: string,
  ): Promise<CloudVaultPreview>;
  syncApplyCloudPayload(payloadJson: string, cloudVersion: number): Promise<number>;
  syncMarkPushed(hash: string, cloudVersion: number): Promise<void>;
  syncFlushLocal(): Promise<void>;
  onExitRequested(cb: () => void): Promise<() => void>;
  confirmAppExit(): Promise<void>;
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
    restoreProfile: (id) => invoke('restore_profile', { id }),
    purgeProfile: (id) => invoke('purge_profile', { id }),
    listKeys: () => invoke('list_keys'),
    generateEd25519Key: (name, passphrase) =>
      invoke('generate_ed25519_key', { name, passphrase: passphrase || null }),
    importKey: (name, privatePem, publicKey, passphrase) =>
      invoke('import_key', { name, privatePem, publicKey, passphrase: passphrase || null }),
    deleteKey: (id) => invoke('delete_key', { id }),
    restoreKey: (id) => invoke('restore_key', { id }),
    purgeKey: (id) => invoke('purge_key', { id }),
    listRecycleBin: () => invoke('list_recycle_bin'),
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
    rdProbe: (sessionId) => invoke('rd_probe', { sessionId }),
    rdRunSetup: (sessionId, osFamily) => invoke('rd_run_setup', { sessionId, osFamily }),
    rdLaunchClient: (localPort, opts) => invoke('rd_launch_client', { localPort, opts }),
    vncStartBridge: (localPort) => invoke('vnc_start_bridge', { localPort }),
    vncStopBridge: (bridgeId) => invoke('vnc_stop_bridge', { bridgeId }),
    stopTunnelsForSession: (sessionId) => invoke('stop_tunnels_for_session', { sessionId }),
    pickShareFolder: () => invoke('pick_share_folder'),
    addCustomEnvTag: (name, color) => invoke('add_custom_env_tag', { name, color }),
    deleteCustomEnvTag: (name) => invoke('delete_custom_env_tag', { name }),
    appLockCapabilities: () => invoke('app_lock_capabilities'),
    appLockVerifyOs: (reason) => invoke('app_lock_verify_os', { reason }),
    vaultGenerateRecoveryKey: () => invoke('vault_generate_recovery_key'),
    vaultExportBackupFile: (password) => invoke('vault_export_backup_file', { password }),
    vaultImportBackupFile: (password) => invoke('vault_import_backup_file', { password }),
    vaultPrepareCloudPush: (email, password, expectedVersion, recoveryMode) =>
      invoke('vault_prepare_cloud_push', { email, password, expectedVersion, recoveryMode }),
    vaultApplyCloudPull: (vaultDto, email, password) =>
      invoke('vault_apply_cloud_pull', {
        ciphertextB64: vaultDto.ciphertextB64,
        nonceB64: vaultDto.nonceB64,
        kdfSaltB64: vaultDto.kdfSaltB64,
        clientWrappedDekB64: vaultDto.clientWrappedDekB64,
        email,
        password,
      }),
    syncGetStatus: () => invoke('sync_get_status'),
    syncGetSecret: () => invoke('sync_get_secret'),
    syncSetSecret: (secret) =>
      invoke('sync_set_secret', { secret, tzName: currentTzInfo().tzName }),
    syncDecryptCloudPreview: (vaultDto, email, password) =>
      invoke('sync_decrypt_cloud_preview', {
        ciphertextB64: vaultDto.ciphertextB64,
        nonceB64: vaultDto.nonceB64,
        kdfSaltB64: vaultDto.kdfSaltB64,
        clientWrappedDekB64: vaultDto.clientWrappedDekB64,
        email,
        password,
        serverUpdatedAt: vaultDto.updatedAt ?? null,
      }),
    syncApplyCloudPayload: (payloadJson, cloudVersion) =>
      invoke('sync_apply_cloud_payload', { payloadJson, cloudVersion }),
    syncMarkPushed: (hash, cloudVersion) => invoke('sync_mark_pushed', { hash, cloudVersion }),
    syncFlushLocal: () => invoke('sync_flush_local'),
    onExitRequested: async (cb) => {
      const { listen } = await import('@tauri-apps/api/event');
      return listen('easyssh-exit-requested', () => cb());
    },
    confirmAppExit: () => invoke('confirm_app_exit'),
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

interface PendingReq<T> {
  resolve: (value: T) => void;
  reject: (err: Error) => void;
  timer: number;
}

interface WebRelayConn {
  ws: WebSocket;
  profileId: string;
  execPending: Map<string, PendingReq<string>>;
  sftpPending: Map<string, PendingReq<unknown>>;
  monitorState: MonitorDeltaState;
  closed: boolean;
}

function createWebTransport(): EasySshTransport {
  const conns = new Map<string, WebRelayConn>();
  const dataListeners = new Set<(sessionId: string, data: string) => void>();
  const exitListeners = new Set<(sessionId: string, reason: string) => void>();

  const requireAuthToken = (): string => {
    const tok = getAccessToken();
    if (!tok) {
      throw new Error('Sign in on the Account tab to connect via the EasySSH web relay.');
    }
    return tok;
  };

  const getConn = (sessionId: string): WebRelayConn => {
    const c = conns.get(sessionId);
    if (!c || c.closed || c.ws.readyState !== WebSocket.OPEN) {
      throw new Error('Web SSH session is not connected.');
    }
    return c;
  };

  const sendExec = (sessionId: string, command: string, timeoutMs = 25000): Promise<string> => {
    const c = getConn(sessionId);
    const reqId = crypto.randomUUID();
    return new Promise((resolve, reject) => {
      const timer = window.setTimeout(() => {
        c.execPending.delete(reqId);
        reject(new Error('Remote command timed out.'));
      }, timeoutMs);
      c.execPending.set(reqId, { resolve, reject, timer });
      c.ws.send(JSON.stringify({ type: 'exec', reqId, command }));
    });
  };

  const sendSftp = <T,>(sessionId: string, frame: Record<string, unknown>, timeoutMs = 30000): Promise<T> => {
    const c = getConn(sessionId);
    const reqId = crypto.randomUUID();
    return new Promise<T>((resolve, reject) => {
      const timer = window.setTimeout(() => {
        c.sftpPending.delete(reqId);
        reject(new Error('SFTP operation timed out.'));
      }, timeoutMs);
      c.sftpPending.set(reqId, {
        resolve: (v) => resolve(v as T),
        reject,
        timer,
      });
      c.ws.send(JSON.stringify({ ...frame, reqId }));
    });
  };

  const buildAuthPayload = (
    token: string,
    profile: ConnectionProfile,
    cols: number,
    rows: number,
    trustHostKey: boolean,
    passwordOverride?: string,
  ) => {
    const sec = webState.secrets.get(profile.id);
    const hostKeyId = `${profile.host}:${profile.port}`;
    const known = webState.knownHosts.get(hostKeyId);
    const authMethod = passwordOverride ? 'password' : profile.authMethod;
    let privateKey: string | undefined;
    let passphrase: string | undefined = sec?.passphrase;
    if (authMethod === 'private_key' && profile.keyId) {
      const k = webState.keys.get(profile.keyId);
      if (k) {
        privateKey = k.privatePem;
        if (!passphrase && k.passphrase) passphrase = k.passphrase;
      }
    }
    return {
      type: 'auth',
      accessToken: token,
      host: profile.host,
      port: profile.port,
      username: profile.username,
      authMethod,
      password: passwordOverride ?? sec?.password,
      privateKey,
      passphrase,
      expectedFingerprint: known?.fingerprintSha256,
      trustHostKey,
      cols,
      rows,
    };
  };

  const openRelayConnection = async (
    profileId: string,
    cols: number,
    rows: number,
    trustHostKey: boolean,
    passwordOverride?: string,
  ): Promise<OpenSessionResult> => {
    const profile = webState.profiles.get(profileId);
    if (!profile) {
      return { success: false, profileId, steps: [], error: 'Connection profile not found.' };
    }
    let token: string;
    try {
      token = requireAuthToken();
    } catch (err) {
      return {
        success: false,
        profileId,
        steps: [
          { step: 1, totalSteps: 4, label: 'Authenticate EasySSH account', state: 'error' },
        ],
        error: err instanceof Error ? err.message : String(err),
      };
    }

    const startMs = performance.now();
    const sessionId = crypto.randomUUID();
    const hostKeyId = `${profile.host}:${profile.port}`;
    const known = webState.knownHosts.get(hostKeyId);
    const wsUrl = buildWsRelayUrl(webState.prefs.syncServerUrl);

    return await new Promise<OpenSessionResult>((resolve) => {
      let settled = false;
      const ws = new WebSocket(wsUrl);
      const conn: WebRelayConn = {
        ws,
        profileId,
        execPending: new Map(),
        sftpPending: new Map(),
        monitorState: { prevCpu: new Map(), prevNet: new Map(), lastNetTs: 0 },
        closed: false,
      };

      const failOpen = (message: string) => {
        if (settled) return;
        settled = true;
        conn.closed = true;
        conns.delete(sessionId);
        try { ws.close(); } catch {}
        resolve({
          success: false,
          profileId,
          steps: [
            { step: 1, totalSteps: 4, label: `Relay handshake (${profile.host}:${profile.port})`, state: 'error' },
          ],
          error: message,
        });
      };

      const timer = window.setTimeout(() => failOpen('Timed out waiting for SSH relay response.'), 20000);

      ws.onopen = () => {
        ws.send(JSON.stringify(buildAuthPayload(token, profile, cols, rows, trustHostKey, passwordOverride)));
      };

      ws.onerror = () => {
        window.clearTimeout(timer);
        failOpen('Could not open secure WebSocket connection to EasySSH relay.');
      };

      ws.onmessage = (ev) => {
        let msg: Record<string, unknown>;
        try {
          msg = JSON.parse(String(ev.data));
        } catch {
          return;
        }
        const type = String(msg.type || '');
        if (type === 'ready' && !settled) {
          window.clearTimeout(timer);
          settled = true;
          const rttMs = Math.round(performance.now() - startMs);
          const fp = String(msg.fingerprint || '');
          if (fp) {
            const now = new Date().toISOString();
            webState.knownHosts.set(hostKeyId, {
              hostKeyId,
              keyType: known?.keyType || 'ssh-hostkey',
              fingerprintSha256: fp,
              firstSeen: known?.firstSeen || now,
              lastSeen: now,
            });
          }
          conns.set(sessionId, conn);
          profile.lastConnected = new Date().toISOString();
          const steps: HandshakeProgress[] = [
            { step: 1, totalSteps: 4, label: `Relay handshake (${profile.host}:${profile.port})`, state: 'done', elapsedMs: rttMs },
            { step: 2, totalSteps: 4, label: 'Verify host key (TOFU)', state: 'done' },
            { step: 3, totalSteps: 4, label: 'Authenticate session', state: 'done' },
            { step: 4, totalSteps: 4, label: 'Allocate xterm-256color PTY', state: 'done' },
          ];
          resolve({ success: true, sessionId, profileId, rttMs, steps });
        } else if (type === 'host_key' && !settled) {
          window.clearTimeout(timer);
          settled = true;
          conn.closed = true;
          try { ws.close(); } catch {}
          const fp = String(msg.fingerprint || '');
          const kt = String(msg.keyType || 'ssh-key');
          resolve({
            success: false,
            profileId,
            steps: [
              { step: 1, totalSteps: 4, label: `Relay handshake (${profile.host}:${profile.port})`, state: 'done' },
              { step: 2, totalSteps: 4, label: 'Verify host key (TOFU)', state: 'error' },
            ],
            hostKeyPrompt: {
              hostKeyId,
              keyType: kt,
              fingerprintSha256: fp,
              isMismatch: Boolean(known && known.fingerprintSha256 !== fp),
              expectedFingerprint: known?.fingerprintSha256,
            },
            error: known ? 'Host key mismatch detected!' : 'New host key — verify fingerprint to trust.',
          });
        } else if (type === 'error' && !settled) {
          window.clearTimeout(timer);
          failOpen(String(msg.message || 'SSH connection rejected.'));
        } else if (type === 'data') {
          const text = String(msg.data ?? '');
          for (const cb of dataListeners) cb(sessionId, text);
        } else if (type === 'exec_result') {
          const id = String(msg.reqId || '');
          const p = conn.execPending.get(id);
          if (p) {
            window.clearTimeout(p.timer);
            conn.execPending.delete(id);
            if (msg.ok) p.resolve(String(msg.output ?? ''));
            else p.reject(new Error(String(msg.output || 'Remote command failed.')));
          }
        } else if (type === 'sftp_result') {
          const id = String(msg.reqId || '');
          const p = conn.sftpPending.get(id);
          if (p) {
            window.clearTimeout(p.timer);
            conn.sftpPending.delete(id);
            if (msg.ok) p.resolve(msg.data);
            else p.reject(new Error(String(msg.error || 'SFTP operation failed.')));
          }
        } else if (type === 'closed') {
          conn.closed = true;
          conns.delete(sessionId);
          for (const cb of exitListeners) cb(sessionId, String(msg.reason || 'Disconnected'));
        }
      };

      ws.onclose = (ev) => {
        window.clearTimeout(timer);
        if (!settled) {
          failOpen(
            ev.code === 1006
              ? 'Connection dropped before SSH session was ready (proxy/network error).'
              : `Connection closed before SSH session was ready (code ${ev.code}).`,
          );
          return;
        }
        if (!conn.closed) {
          conn.closed = true;
          conns.delete(sessionId);
          const specific =
            ev.code === 1006
              ? 'WebSocket dropped abnormally (proxy/nginx restart or network drop)'
              : ev.code === 1001
                ? 'Relay server is restarting (code 1001)'
                : ev.code === 1011
                  ? 'Relay server encountered an error (code 1011)'
                  : ev.reason || `Connection closed (code ${ev.code})`;
          for (const cb of exitListeners) cb(sessionId, specific);
        }
        for (const p of conn.execPending.values()) {
          window.clearTimeout(p.timer);
          p.reject(new Error('Session closed.'));
        }
        conn.execPending.clear();
        for (const p of conn.sftpPending.values()) {
          window.clearTimeout(p.timer);
          p.reject(new Error('Session closed.'));
        }
        conn.sftpPending.clear();
      };
    });
  };

  const detectRuntime = async (sessionId: string): Promise<'docker' | 'podman' | 'none'> => {
    const out = (
      await sendExec(
        sessionId,
        'if command -v docker >/dev/null 2>&1; then echo docker; elif command -v podman >/dev/null 2>&1; then echo podman; else echo none; fi',
        8000,
      )
    ).trim();
    if (out === 'docker' || out === 'podman') return out;
    return 'none';
  };

  return {
    isDesktop: false,
    async listProfiles() {
      await hydrateWebSecureCacheOnce();
      pruneExpiredWebTombstones();
      return [...webState.profiles.values()]
        .filter((p) => !p.deleted && !p.purged)
        .sort((a, b) => (b.lastConnected || '').localeCompare(a.lastConnected || ''));
    },
    async saveProfile(draft) {
      await hydrateWebSecureCacheOnce();
      const saved: ConnectionProfile = {
        ...draft.profile,
        id: draft.profile.id || crypto.randomUUID(),
        updatedAt: new Date().toISOString(),
        deleted: false,
        deletedAt: null,
        purged: false,
      };
      webState.profiles.set(saved.id, saved);
      const prevSec = webState.secrets.get(saved.id) ?? {};
      webState.secrets.set(saved.id, {
        password: draft.password || prevSec.password,
        passphrase: draft.passphrase || prevSec.passphrase,
      });
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
      return saved;
    },
    async deleteProfile(id) {
      await hydrateWebSecureCacheOnce();
      const existing = webState.profiles.get(id);
      if (existing) {
        const now = new Date().toISOString();
        existing.deleted = true;
        existing.deletedAt = now;
        existing.updatedAt = now;
        existing.purged = false;
      }
      pruneExpiredWebTombstones();
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
    },
    async restoreProfile(id) {
      await hydrateWebSecureCacheOnce();
      const existing = webState.profiles.get(id);
      if (existing && !existing.purged) {
        existing.deleted = false;
        existing.deletedAt = null;
        existing.updatedAt = new Date().toISOString();
      }
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
    },
    async purgeProfile(id) {
      await hydrateWebSecureCacheOnce();
      const existing = webState.profiles.get(id);
      const now = new Date().toISOString();
      if (existing) {
        existing.deleted = true;
        existing.purged = true;
        existing.deletedAt = now;
        existing.updatedAt = now;
      }
      webState.secrets.delete(id);
      pruneExpiredWebTombstones();
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
    },
    async listKeys() {
      await hydrateWebSecureCacheOnce();
      pruneExpiredWebTombstones();
      return [...webState.keys.values()]
        .filter((k) => !k.deleted && !k.purged)
        .map((k) => ({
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
      await hydrateWebSecureCacheOnce();
      const kp = await generateEd25519KeyPair(name);
      const id = crypto.randomUUID();
      const now = new Date().toISOString();
      webState.keys.set(id, {
        id,
        name,
        keyType: 'ssh-ed25519',
        privatePem: kp.privatePem,
        publicKey: kp.publicKey,
        passphrase: passphrase || null,
        updatedAt: now,
        deleted: false,
        deletedAt: null,
        purged: false,
        fingerprint: kp.fingerprint,
      });
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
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
      await hydrateWebSecureCacheOnce();
      const id = crypto.randomUUID();
      const now = new Date().toISOString();
      const fp = publicKey.trim()
        ? await sha256FingerprintFromOpenSshPub(publicKey)
        : 'SHA256:imported';
      const warning = detectWeakKeyWarning(publicKey + '\n' + privatePem);
      const keyType = publicKey.trim().split(/\s+/)[0] || 'ssh-key';
      webState.keys.set(id, {
        id,
        name,
        keyType,
        privatePem,
        publicKey,
        passphrase: passphrase || null,
        updatedAt: now,
        deleted: false,
        deletedAt: null,
        purged: false,
        fingerprint: fp,
        warning,
      });
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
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
      await hydrateWebSecureCacheOnce();
      const k = webState.keys.get(id);
      if (k) {
        const now = new Date().toISOString();
        k.deleted = true;
        k.deletedAt = now;
        k.updatedAt = now;
        k.purged = false;
      }
      pruneExpiredWebTombstones();
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
    },
    async restoreKey(id) {
      await hydrateWebSecureCacheOnce();
      const k = webState.keys.get(id);
      if (k && !k.purged) {
        k.deleted = false;
        k.deletedAt = null;
        k.updatedAt = new Date().toISOString();
      }
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
    },
    async purgeKey(id) {
      await hydrateWebSecureCacheOnce();
      const k = webState.keys.get(id);
      const now = new Date().toISOString();
      if (k) {
        k.deleted = true;
        k.purged = true;
        k.deletedAt = now;
        k.updatedAt = now;
        k.privatePem = '';
        k.publicKey = '';
        k.passphrase = null;
      }
      pruneExpiredWebTombstones();
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
    },
    async listRecycleBin() {
      await hydrateWebSecureCacheOnce();
      return listWebRecycleBin();
    },
    async deployPublicKey(keyId, profileId, passwordOverride) {
      const key = webState.keys.get(keyId);
      if (!key?.publicKey.trim()) throw new Error('Key not found or missing public key.');
      const res = await openRelayConnection(profileId, 80, 24, true, passwordOverride);
      if (!res.success || !res.sessionId) {
        throw new Error(res.error || 'Could not connect to deploy public key.');
      }
      try {
        const qPub = shellQuote(key.publicKey.trim());
        await sendExec(
          res.sessionId,
          `mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && (grep -qxF ${qPub} ~/.ssh/authorized_keys || echo ${qPub} >> ~/.ssh/authorized_keys) && chmod 600 ~/.ssh/authorized_keys && echo OK`,
          15000,
        );
        return `Installed ${key.name} into ~/.ssh/authorized_keys.`;
      } finally {
        const c = conns.get(res.sessionId);
        if (c) {
          c.closed = true;
          c.ws.send(JSON.stringify({ type: 'close' }));
          c.ws.close();
          conns.delete(res.sessionId);
        }
      }
    },
    async importSshConfig(rawText) {
      if (!rawText) return [];
      const parsed = parseSshConfigLocal(rawText);
      for (const p of parsed) webState.profiles.set(p.id, p);
      return parsed;
    },
    async listKnownHosts() {
      return [...webState.knownHosts.values()];
    },
    async removeKnownHost(hostKeyId) {
      webState.knownHosts.delete(hostKeyId);
    },
    async getPreferences() {
      return { ...webState.prefs };
    },
    async savePreferences(next) {
      webState.prefs = { ...next };
      return { ...webState.prefs };
    },
    async setWindowTheme() {},
    async testConnect(profileId, trustHostKey = false) {
      const res = await openRelayConnection(profileId, 80, 24, trustHostKey);
      if (res.success && res.sessionId) {
        const c = conns.get(res.sessionId);
        if (c) {
          c.closed = true;
          try { c.ws.send(JSON.stringify({ type: 'close' })); c.ws.close(); } catch {}
          conns.delete(res.sessionId);
        }
      }
      return {
        success: res.success,
        rttMs: res.rttMs ?? undefined,
        steps: res.steps,
        error: res.error ?? undefined,
        hostKeyPrompt: res.hostKeyPrompt ?? undefined,
      };
    },
    async openSession(profileId, cols, rows, trustHostKey = false) {
      return openRelayConnection(profileId, cols, rows, trustHostKey);
    },
    async terminalWrite(sessionId, data) {
      const c = conns.get(sessionId);
      if (c && !c.closed && c.ws.readyState === WebSocket.OPEN) {
        c.ws.send(JSON.stringify({ type: 'data', data }));
      }
    },
    async terminalResize(sessionId, cols, rows) {
      const c = conns.get(sessionId);
      if (c && !c.closed && c.ws.readyState === WebSocket.OPEN) {
        c.ws.send(JSON.stringify({ type: 'resize', cols, rows }));
      }
    },
    async closeSession(sessionId) {
      const c = conns.get(sessionId);
      if (!c) return;
      c.closed = true;
      try { c.ws.send(JSON.stringify({ type: 'close' })); c.ws.close(); } catch {}
      conns.delete(sessionId);
    },
    async onTerminalData(cb) {
      dataListeners.add(cb);
      return () => { dataListeners.delete(cb); };
    },
    async onTerminalExit(cb) {
      exitListeners.add(cb);
      return () => { exitListeners.delete(cb); };
    },
    async diagnoseHost(host, port) {
      try {
        requireAuthToken();
      } catch (err) {
        return { host, port, tcpReachable: false, error: err instanceof Error ? err.message : String(err) };
      }
      const apiBase = buildApiBase(webState.prefs.syncServerUrl);
      const resp = await apiFetch(apiBase, '/v1/relay/diagnose', {
        method: 'POST',
        body: JSON.stringify({ host, port }),
      });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) {
        return { host, port, tcpReachable: false, error: data.error || 'Diagnostics probe failed.' };
      }
      return data as DiagnosticsResult;
    },
    async sendWol() {
      throw new Error('Wake-on-LAN sends local UDP broadcasts — use EasySSH Desktop or Android on your home network.');
    },
    async getDataDirStatus() {
      return { isPortable: false, configured: true, dataDir: null, defaultDir: '' };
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
    sftpList: (sessionId, path) =>
      sendSftp<SftpListResult>(sessionId, { type: 'sftp_list', path }),
    sftpReadText: (sessionId, path) =>
      sendSftp<string>(sessionId, { type: 'sftp_read_text', path }),
    sftpWriteText: async (sessionId, path, content) => {
      await sendSftp<null>(sessionId, { type: 'sftp_write_text', path, content });
    },
    sftpMkdir: async (sessionId, path) => {
      await sendSftp<null>(sessionId, { type: 'sftp_mkdir', path });
    },
    sftpRename: async (sessionId, oldPath, newPath) => {
      await sendSftp<null>(sessionId, { type: 'sftp_rename', oldPath, newPath });
    },
    sftpDelete: async (sessionId, path, isDir, recursive) => {
      await sendSftp<null>(sessionId, { type: 'sftp_delete', path, isDir, recursive });
    },
    sftpChmod: async (sessionId, path, octalMode) => {
      await sendSftp<null>(sessionId, { type: 'sftp_chmod', path, octalMode });
    },
    sftpUploadBytes: (sessionId, remotePath, bytesB64) =>
      sendSftp<number>(sessionId, { type: 'sftp_upload_bytes', remotePath, bytesB64 }, 60000),
    sftpDownloadBytes: (sessionId, remotePath) =>
      sendSftp<string>(sessionId, { type: 'sftp_download_bytes', remotePath }, 60000),
    async monitorSnapshot(sessionId) {
      const c = getConn(sessionId);
      const raw = await sendExec(sessionId, buildMonitorScript(), 15000);
      return parseMonitorSnapshot(raw, c.monitorState);
    },
    async opsListProcesses(sessionId) {
      const raw = await sendExec(sessionId, 'ps aux --sort=-%cpu | head -n 120', 12000);
      return parsePsAux(raw);
    },
    async opsKillProcess(sessionId, pid, signal, useSudo) {
      const safePid = validatePid(pid);
      const sig = signal === 'SIGKILL' ? '-KILL' : '-TERM';
      await sendExec(sessionId, opsCmd(useSudo, ['kill', sig, String(safePid)]), 10000);
    },
    async opsListSystemd(sessionId) {
      const raw = await sendExec(
        sessionId,
        'systemctl list-units --type=service --all --no-pager --no-legend 2>/dev/null',
        12000,
      );
      return parseSystemctlUnits(raw);
    },
    async opsSystemdAction(sessionId, unit, action, useSudo) {
      const safeUnit = validateSystemdUnit(unit);
      await sendExec(sessionId, opsCmd(useSudo, ['systemctl', action, safeUnit]), 20000);
    },
    async opsFetchJournal(sessionId, unit, lines, useSudo) {
      const safeUnit = validateSystemdUnit(unit);
      const n = String(Math.min(500, Math.max(10, Math.floor(lines))));
      return sendExec(sessionId, opsCmd(useSudo, ['journalctl', '-u', safeUnit, '-n', n, '--no-pager']), 15000);
    },
    async opsSecurityPosture(sessionId) {
      const raw = await sendExec(sessionId, buildSecurityPostureScript(), 15000);
      return parseSecurityPosture(raw);
    },
    async dockerList(sessionId, useSudo) {
      const runtime = await detectRuntime(sessionId);
      if (runtime === 'none') {
        return { runtime, containers: [], error: 'Neither docker nor podman is installed on this host.' };
      }
      const psRaw = await sendExec(sessionId, opsCmd(useSudo, [runtime, 'ps', '-a', '--format', '{{json .}}']), 15000);
      if (psRaw.toLowerCase().includes('permission denied')) {
        return {
          runtime,
          containers: [],
          error: "Permission denied. Enable 'Use sudo -n for Docker/Systemd' in this host profile.",
        };
      }
      const containers = parseDockerPsJson(psRaw);
      if (containers.length > 0) {
        try {
          const statsRaw = await sendExec(
            sessionId,
            opsCmd(useSudo, [runtime, 'stats', '--no-stream', '--format', '{{json .}}']),
            12000,
          );
          mergeDockerStats(containers, statsRaw);
        } catch {
          // stats are optional enrichment
        }
      }
      return { runtime, containers };
    },
    async dockerAction(sessionId, runtime, containerId, action, useSudo) {
      if (runtime !== 'docker' && runtime !== 'podman') throw new Error('Unsupported container runtime.');
      const safeId = validateContainerId(containerId);
      const args = action === 'rm' ? [runtime, 'rm', '-f', safeId] : [runtime, action, safeId];
      await sendExec(sessionId, opsCmd(useSudo, args), 30000);
    },
    async dockerLogs(sessionId, runtime, containerId, tail, useSudo) {
      if (runtime !== 'docker' && runtime !== 'podman') throw new Error('Unsupported container runtime.');
      const safeId = validateContainerId(containerId);
      const n = String(Math.min(1000, Math.max(20, Math.floor(tail))));
      return sendExec(sessionId, opsCmd(useSudo, [runtime, 'logs', '--tail', n, safeId]), 15000);
    },
    async dockerInspect(sessionId, runtime, containerId, useSudo) {
      if (runtime !== 'docker' && runtime !== 'podman') throw new Error('Unsupported container runtime.');
      const safeId = validateContainerId(containerId);
      return sendExec(sessionId, opsCmd(useSudo, [runtime, 'inspect', safeId]), 15000);
    },
    async dockerImagesVolumes(sessionId, runtime, useSudo) {
      if (runtime !== 'docker' && runtime !== 'podman') throw new Error('Unsupported container runtime.');
      const imgs = await sendExec(
        sessionId,
        opsCmd(useSudo, [runtime, 'images', '--format', '{{.Repository}}:{{.Tag}}\t{{.Size}}\t{{.ID}}']),
        12000,
      ).catch(() => '');
      const vols = await sendExec(
        sessionId,
        opsCmd(useSudo, [runtime, 'volume', 'ls', '--format', '{{.Name}}\t{{.Driver}}']),
        12000,
      ).catch(() => '');
      return [imgs, vols];
    },
    async dockerPruneImages(sessionId, runtime, useSudo) {
      if (runtime !== 'docker' && runtime !== 'podman') throw new Error('Unsupported container runtime.');
      return sendExec(sessionId, opsCmd(useSudo, [runtime, 'image', 'prune', '-f']), 30000);
    },
    async dockerComposeAction(sessionId, project, action, useSudo) {
      const safeProj = validateContainerId(project);
      const prefix = useSudo ? 'sudo -n ' : '';
      const sub = action === 'up' ? 'up -d' : action === 'restart' ? 'restart' : 'down';
      return sendExec(sessionId, `${prefix}docker compose -p ${shellQuote(safeProj)} ${sub}`, 60000);
    },
    async opsPowerAction(sessionId, action, useSudo) {
      const args = action === 'reboot' ? ['shutdown', '-r', 'now'] : ['shutdown', '-h', 'now'];
      return sendExec(sessionId, opsCmd(useSudo, args), 10000);
    },
    async opsXrdpStatus() {
      throw new Error(
        'Remote Desktop is not supported in web browsers. Download the EasySSH app for Windows or Android to use Remote Desktop.',
      );
    },
    async opsExecRaw(sessionId, command) {
      return sendExec(sessionId, command, 25000);
    },
    async startLocalTunnel() {
      throw new Error('Browsers cannot bind local TCP sockets — copy the OpenSSH command shown or use EasySSH Desktop/Android.');
    },
    async stopLocalTunnel() {},
    async listActiveTunnels() {
      return [];
    },
    async launchMstsc() {
      throw new Error(
        'Remote Desktop is not supported in web browsers. Download the EasySSH app for Windows, Linux, or Android to use Remote Desktop.',
      );
    },
    async rdProbe() {
      throw new Error('Remote Desktop is not supported in web browsers.');
    },
    async rdRunSetup() {
      throw new Error('Remote Desktop is not supported in web browsers.');
    },
    async rdLaunchClient() {
      throw new Error('Remote Desktop is not supported in web browsers.');
    },
    async vncStartBridge() {
      throw new Error('Remote Desktop is not supported in web browsers.');
    },
    async vncStopBridge() {},
    async stopTunnelsForSession() {},
    async pickShareFolder() {
      return null;
    },
    async addCustomEnvTag(name, color) {
      const norm = name.trim().replace(/\s+/g, ' ').toLowerCase();
      if (!norm || norm.length > 24 || !/^[a-z0-9 _-]+$/.test(norm)) {
        throw new Error('Custom tag name must be 1–24 chars (letters, numbers, spaces, _, -).');
      }
      if (['none', 'dev', 'staging', 'prod'].includes(norm)) {
        throw new Error(`'${norm.toUpperCase()}' is a reserved built-in tag.`);
      }
      const list = [...(webState.prefs.customEnvTags ?? [])];
      if (list.length >= 8) throw new Error('Maximum of 8 custom environment tags allowed.');
      if (list.some((t) => t.name.toLowerCase() === norm)) throw new Error('Tag already exists.');
      if (list.some((t) => t.color === color)) throw new Error('Swatch color is already used by another tag.');
      list.push({ name: norm, color: color as any });
      webState.prefs = { ...webState.prefs, customEnvTags: list };
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
      return { ...webState.prefs };
    },
    async deleteCustomEnvTag(name) {
      const norm = name.trim().toLowerCase();
      const list = (webState.prefs.customEnvTags ?? []).filter((t) => t.name.toLowerCase() !== norm);
      let moved = 0;
      const now = new Date().toISOString();
      for (const p of webState.profiles.values()) {
        if (!p.purged && p.envTag.toLowerCase() === norm) {
          p.envTag = 'none';
          p.updatedAt = now;
          moved++;
        }
      }
      webState.prefs = { ...webState.prefs, customEnvTags: list };
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
      return [{ ...webState.prefs }, moved];
    },
    async appLockCapabilities() {
      return {
        platform: 'web',
        biometricsAvailable: false,
        nativePasskeyAvailable: typeof PublicKeyCredential !== 'undefined',
        label: 'WebAuthn Passkey / Account Password',
      };
    },
    async appLockVerifyOs() {
      throw new Error('Use WebAuthn Passkey or Account Password in web browsers.');
    },
    async vaultGenerateRecoveryKey() {
      return generateRecoveryKey();
    },
    async vaultExportBackupFile(password) {
      if (password.length < 8) {
        throw new Error('Backup passphrase must be at least 8 characters.');
      }
      const env = await exportEncryptedBackup(JSON.stringify(exportWebVaultPayload()), password);
      const filename = `easyssh-backup-${new Date().toISOString().slice(0, 10)}.easyssh`;
      const blob = new Blob([JSON.stringify(env, null, 2)], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      a.click();
      URL.revokeObjectURL(url);
      return filename;
    },
    async vaultImportBackupFile(password, envelopeJson) {
      if (!envelopeJson) {
        throw new Error('Select a .easyssh backup file first.');
      }
      const env = JSON.parse(envelopeJson) as BackupFileEnvelope;
      const pt = await importEncryptedBackup(env, password);
      const payload = JSON.parse(pt) as VaultPayload;
      const count = mergeWebVaultPayload(payload);
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
      return count;
    },
    async vaultPrepareCloudPush(email, password, expectedVersion, recoveryMode) {
      return buildCloudVaultPush(
        JSON.stringify(exportWebVaultPayload()),
        email,
        password,
        expectedVersion,
        recoveryMode,
      );
    },
    async vaultApplyCloudPull(vaultDto, email, password) {
      const pt = await decryptCloudVaultPull(vaultDto, email, password);
      const payload = JSON.parse(pt) as VaultPayload;
      const count = mergeWebVaultPayload(payload);
      touchWebLocalChange();
      await flushWebSecureCache().catch(() => {});
      return count;
    },
    async syncGetStatus() {
      await hydrateWebSecureCacheOnce();
      const pt = JSON.stringify(exportWebVaultPayload());
      const localSummary = await summarizeVaultJson(pt, webState.syncMeta.localSavedAtUtc);
      const secret = await webSecureCache.loadSyncSecret();
      return {
        hasSyncSecret: Boolean(secret),
        meta: { ...webState.syncMeta },
        localSummary,
      };
    },
    async syncGetSecret() {
      return webSecureCache.loadSyncSecret();
    },
    async syncSetSecret(secret) {
      if (!secret) {
        await clearWebInMemoryAndCache();
        return;
      }
      const { tzName } = currentTzInfo();
      webState.syncMeta.localSavedTzName = tzName;
      await webSecureCache.saveSyncSecret(secret);
      await flushWebSecureCache().catch(() => {});
    },
    async syncDecryptCloudPreview(vaultDto, email, password) {
      const pt = await decryptCloudVaultPull(vaultDto, email, password);
      const summary = await summarizeVaultJson(pt, vaultDto.updatedAt ?? null);
      return { payloadJson: pt, summary };
    },
    async syncApplyCloudPayload(payloadJson, cloudVersion) {
      const payload = JSON.parse(payloadJson) as VaultPayload;
      const count = replaceWebVaultPayload(payload);
      const summary = await summarizeVaultJson(payloadJson, payload.savedAtUtc ?? null);
      webState.syncMeta.lastSyncedHash = summary.hash;
      webState.syncMeta.lastSyncedCloudVersion = cloudVersion;
      webState.syncMeta.lastSyncedAtUtc = new Date().toISOString();
      webState.syncMeta.localSavedAtUtc = summary.savedAtUtc ?? webState.syncMeta.lastSyncedAtUtc;
      if (summary.savedTzOffsetMinutes != null) {
        webState.syncMeta.localSavedTzOffsetMinutes = summary.savedTzOffsetMinutes;
      }
      if (summary.savedTzName) {
        webState.syncMeta.localSavedTzName = summary.savedTzName;
      }
      webState.syncMeta.localDirty = false;
      await flushWebSecureCache().catch(() => {});
      return count;
    },
    async syncMarkPushed(hash, cloudVersion) {
      webState.syncMeta.lastSyncedHash = hash;
      webState.syncMeta.lastSyncedCloudVersion = cloudVersion;
      webState.syncMeta.lastSyncedAtUtc = new Date().toISOString();
      webState.syncMeta.localDirty = false;
      await flushWebSecureCache().catch(() => {});
    },
    async syncFlushLocal() {
      await flushWebSecureCache().catch(() => {});
    },
    async onExitRequested() {
      return () => {};
    },
    async confirmAppExit() {},
  };
}

let singleton: EasySshTransport | null = null;
export function getTransport(): EasySshTransport {
  if (!singleton) {
    singleton = isTauriRuntime() ? createTauriTransport() : createWebTransport();
  }
  return singleton;
}
