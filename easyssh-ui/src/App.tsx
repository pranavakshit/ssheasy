import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Activity,
  Box,
  FolderOpen,
  KeyRound,
  Loader2,
  Lock,
  Network,
  Power,
  RefreshCw,
  Server,
  Settings,
  Terminal,
  FileCode2,
  UserCircle2,
  Shield,
  Trash2,
} from 'lucide-react';
import { applyTheme, getStoredTheme, subscribeThemeChanges } from './platform/theme';
import {
  buildApiBase,
  getAuthState,
  subscribeAuth,
  tryRefreshSession,
  type AuthState,
} from './platform/authStore';
import {
  buildBestEffortKeepaliveSync,
  formatConflictTimestampLines,
  getSyncState,
  resolveSyncConflict,
  setOnVaultUpdated,
  subscribeSync,
  syncNow,
  type SyncStateSnapshot,
} from './platform/syncEngine';
import { getTransport } from './platform/transport';
import type {
  AppPreferences,
  ConnectionProfile,
  DataDirStatus,
  KnownHostEntry,
  NavSection,
  OpenSessionResult,
  RecycleBinItem,
  StoredKeySummary,
  TerminalTabSession,
  ThemeMode,
} from './platform/types';
import { AccountDeletionScreen } from './components/AccountDeletionScreen';
import { Modal } from './components/Modal';
import { RecycleBinModal } from './components/RecycleBinModal';
import { HostsView } from './views/HostsView';
import { AccountView } from './views/AccountView';
import { ContainersView } from './views/ContainersView';
import { KeysView } from './views/KeysView';
import { MonitorView } from './views/MonitorView';
import { SettingsView } from './views/SettingsView';
import { SftpView } from './views/SftpView';
import { SnippetsView } from './views/SnippetsView';
import { TerminalView } from './views/TerminalView';
import { TunnelsView } from './views/TunnelsView';

const DEFAULT_PREFS: AppPreferences = {
  themeMode: getStoredTheme(),
  scrollbackLines: 10000,
  monitorIntervalSecs: 2,
  sftpPollSecs: 3,
  clipboardClearSecs: 30,
  syncServerUrl: 'https://easyssh.pranavakshit.in',
  biometricLockEnabled: false,
  flagSecureEnabled: true,
};

interface Toast {
  id: number;
  message: string;
  kind: 'info' | 'success' | 'error';
}

const RECONNECT_DELAYS_SECS = [1, 2, 4, 8, 16, 32] as const;

function isNonRetryableError(msg?: string | null, hostKeyPrompt?: unknown): boolean {
  if (hostKeyPrompt) return true;
  if (!msg) return false;
  return /auth(entication)?\s*(rejected|failed)|permission denied|invalid\s+(email|password|credentials|passphrase)|wrong\s+passphrase|ssrf|blocked by|host key mismatch|unauthorized/i.test(
    msg,
  );
}

function cleanExitReason(reason?: string): string {
  const r = (reason ?? '').trim();
  if (!r || r.toLowerCase() === 'disconnected') {
    return 'Connection closed unexpectedly';
  }
  return r;
}

export function App() {
  const transport = getTransport();
  const [section, setSection] = useState<NavSection>(() => {
    if (typeof window !== 'undefined' && new URLSearchParams(window.location.search).get('reset')) {
      return 'account';
    }
    return 'hosts';
  });
  const [profiles, setProfiles] = useState<ConnectionProfile[]>([]);
  const [keys, setKeys] = useState<StoredKeySummary[]>([]);
  const [recycleItems, setRecycleItems] = useState<RecycleBinItem[]>([]);
  const [recycleOpen, setRecycleOpen] = useState(false);
  const [knownHosts, setKnownHosts] = useState<KnownHostEntry[]>([]);
  const [prefs, setPrefs] = useState<AppPreferences>(DEFAULT_PREFS);
  const prefsRef = useRef<AppPreferences>(DEFAULT_PREFS);
  const [dataDirStatus, setDataDirStatus] = useState<DataDirStatus | null>(null);
  const [portableInput, setPortableInput] = useState('');
  const [toasts, setToasts] = useState<Toast[]>([]);
  const [, setThemeTick] = useState(0);
  const [authState, setAuthStateView] = useState<AuthState>(() => getAuthState());
  const [authChecking, setAuthChecking] = useState(true);
  const [offlineMode, setOfflineMode] = useState(false);
  const [syncState, setSyncState] = useState<SyncStateSnapshot>(() => getSyncState());
  const [conflictBusy, setConflictBusy] = useState(false);
  const [exitDialog, setExitDialog] = useState<{
    open: boolean;
    phase: 'syncing' | 'done' | 'error';
    message: string;
  }>({ open: false, phase: 'syncing', message: 'Syncing with cloud…' });
  const authInitDoneRef = useRef(false);
  const manualClosedSessionsRef = useRef<Set<string>>(new Set());
  const hasResetToken =
    typeof window !== 'undefined' && Boolean(new URLSearchParams(window.location.search).get('reset'));

  const [tabs, setTabs] = useState<TerminalTabSession[]>([]);
  const [activeSessionId, setActiveSessionId] = useState<string | null>(null);
  const tabsRef = useRef<TerminalTabSession[]>([]);
  const activeSessionIdRef = useRef<string | null>(null);
  const writersRef = useRef<Map<string, (data: string) => void>>(new Map());
  const pendingBufRef = useRef<Map<string, string[]>>(new Map());
  const sessionToTabRef = useRef<Map<string, string>>(new Map());
  const reconnectTimersRef = useRef<Map<string, { timeout: number; tick: number }>>(new Map());

  useEffect(() => {
    tabsRef.current = tabs;
  }, [tabs]);

  useEffect(() => {
    activeSessionIdRef.current = activeSessionId;
  }, [activeSessionId]);

  useEffect(() => {
    prefsRef.current = prefs;
  }, [prefs]);

  const clearReconnectTimer = useCallback((tabId: string) => {
    const entry = reconnectTimersRef.current.get(tabId);
    if (entry) {
      window.clearTimeout(entry.timeout);
      window.clearInterval(entry.tick);
      reconnectTimersRef.current.delete(tabId);
    }
  }, []);

  const writeSystemLine = useCallback((tabId: string, text: string) => {
    const writer = writersRef.current.get(tabId);
    if (writer) {
      writer(text);
    } else {
      const buf = pendingBufRef.current.get(tabId) ?? [];
      buf.push(text);
      pendingBufRef.current.set(tabId, buf);
    }
  }, []);

  const pushToast = useCallback((message: string, kind: 'info' | 'success' | 'error' = 'info') => {
    const id = Date.now() + Math.random();
    setToasts((prev) => [...prev.slice(-3), { id, message, kind }]);
    window.setTimeout(() => {
      setToasts((prev) => prev.filter((t) => t.id !== id));
    }, 4500);
  }, []);

  const refresh = useCallback(async () => {
    const status = await transport.getDataDirStatus();
    setDataDirStatus(status);
    setPortableInput((prev) => prev || status.dataDir || status.defaultDir);
    if (status.isPortable && !status.configured) {
      return;
    }
    const [p, k, kh, pr, rb] = await Promise.all([
      transport.listProfiles(),
      transport.listKeys(),
      transport.listKnownHosts(),
      transport.getPreferences(),
      transport.listRecycleBin(),
    ]);
    setProfiles(p);
    setKeys(k);
    setKnownHosts(kh);
    setRecycleItems(rb);
    const mergedPrefs = { ...pr, themeMode: pr.themeMode || getStoredTheme() };
    setPrefs(mergedPrefs);
    prefsRef.current = mergedPrefs;
    if (!authInitDoneRef.current) {
      authInitDoneRef.current = true;
      try {
        const ok = await tryRefreshSession(buildApiBase(mergedPrefs.syncServerUrl));
        if (ok) {
          syncNow(buildApiBase(mergedPrefs.syncServerUrl), 'launch').catch(() => {});
        }
      } finally {
        setAuthChecking(false);
      }
    }
  }, [transport]);

  const runGracefulExit = useCallback(async () => {
    const apiBase = buildApiBase(prefsRef.current.syncServerUrl);
    setExitDialog({ open: true, phase: 'syncing', message: 'Syncing with cloud…' });
    await transport.syncFlushLocal().catch(() => {});
    const auth = getAuthState();
    if (!auth.accessToken || !auth.user || auth.user.deletionScheduledAt) {
      if (transport.isDesktop) {
        await transport.confirmAppExit();
      } else {
        setExitDialog({
          open: true,
          phase: 'done',
          message: 'Local changes saved securely. Safe to close this browser tab.',
        });
      }
      return;
    }
    try {
      const stage = await Promise.race([
        syncNow(apiBase, 'exit'),
        new Promise<'timeout'>((resolve) => window.setTimeout(() => resolve('timeout'), 12_000)),
      ]);
      if (stage === 'conflict') {
        setExitDialog((prev) => ({ ...prev, open: false }));
        return;
      }
      if (stage === 'error') {
        setExitDialog({
          open: true,
          phase: 'error',
          message: getSyncState().error || 'Could not sync with cloud (local copy is saved).',
        });
        return;
      }
      if (transport.isDesktop) {
        setExitDialog({ open: true, phase: 'done', message: 'Synced — closing EasySSH…' });
        await transport.confirmAppExit();
      } else {
        setExitDialog({
          open: true,
          phase: 'done',
          message: 'Synced with cloud — safe to close this browser tab.',
        });
      }
    } catch (err) {
      setExitDialog({
        open: true,
        phase: 'error',
        message: err instanceof Error ? err.message : 'Sync interrupted (local copy is saved).',
      });
    }
  }, [transport]);

  useEffect(() => {
    const unsubAuth = subscribeAuth((next) => {
      setAuthStateView(next);
      if (next.accessToken) {
        setOfflineMode(false);
      }
    });
    const unsubSync = subscribeSync(setSyncState);
    setOnVaultUpdated(() => {
      refresh().catch(() => {});
    });
    refresh().catch((e) => {
      pushToast(String(e), 'error');
      setAuthChecking(false);
    });
    const unsubTheme = subscribeThemeChanges(() => setThemeTick((t) => t + 1));

    let unData: (() => void) | null = null;
    let unExit: (() => void) | null = null;
    let unCloseReq: (() => void) | null = null;

    const attemptReconnect = (tabId: string, attemptIdx: number, manual = false) => {
      clearReconnectTimer(tabId);
      const tab = tabsRef.current.find((t) => t.tabId === tabId);
      if (!tab) return;

      if (!manual && attemptIdx >= RECONNECT_DELAYS_SECS.length) {
        setTabs((prev) =>
          prev.map((t) =>
            t.tabId === tabId
              ? { ...t, reconnecting: false, reconnectExhausted: true, reconnectNextInSecs: undefined }
              : t,
          ),
        );
        return;
      }

      const runNow = async () => {
        clearReconnectTimer(tabId);
        const curTab = tabsRef.current.find((t) => t.tabId === tabId);
        if (!curTab) return;
        setTabs((prev) =>
          prev.map((t) =>
            t.tabId === tabId
              ? { ...t, reconnecting: true, reconnectAttempt: manual ? 1 : attemptIdx + 1, reconnectNextInSecs: 0 }
              : t,
          ),
        );
        try {
          const res = await transport.openSession(curTab.profile.id, 100, 30, false);
          if (!tabsRef.current.some((t) => t.tabId === tabId)) {
            if (res.sessionId) transport.closeSession(res.sessionId).catch(() => {});
            return;
          }
          if (res.success && res.sessionId) {
            const oldSid = curTab.sessionId;
            sessionToTabRef.current.delete(oldSid);
            sessionToTabRef.current.set(res.sessionId, tabId);
            setTabs((prev) =>
              prev.map((t) =>
                t.tabId === tabId
                  ? {
                      ...t,
                      sessionId: res.sessionId!,
                      rttMs: res.rttMs,
                      connected: true,
                      exitReason: undefined,
                      reconnecting: false,
                      reconnectAttempt: 0,
                      reconnectNextInSecs: undefined,
                      reconnectExhausted: false,
                      reconnectCancelled: false,
                    }
                  : t,
              ),
            );
            if (activeSessionIdRef.current === oldSid) {
              setActiveSessionId(res.sessionId);
            }
            const label = manual
              ? `\r\n\x1b[32m[EasySSH] Reconnected to ${curTab.profile.name}\x1b[0m\r\n`
              : `\r\n\x1b[32m[EasySSH] Reconnected (attempt ${attemptIdx + 1}/${RECONNECT_DELAYS_SECS.length})\x1b[0m\r\n`;
            writeSystemLine(tabId, label);
            return;
          }
          const errMsg = cleanExitReason(res.error ?? undefined);
          if (isNonRetryableError(res.error, res.hostKeyPrompt)) {
            setTabs((prev) =>
              prev.map((t) =>
                t.tabId === tabId
                  ? { ...t, exitReason: errMsg, reconnecting: false, reconnectNextInSecs: undefined, reconnectCancelled: true }
                  : t,
              ),
            );
            return;
          }
          setTabs((prev) => prev.map((t) => (t.tabId === tabId ? { ...t, exitReason: errMsg } : t)));
          if (!manual) {
            attemptReconnect(tabId, attemptIdx + 1, false);
          } else {
            setTabs((prev) =>
              prev.map((t) => (t.tabId === tabId ? { ...t, reconnecting: false, reconnectNextInSecs: undefined } : t)),
            );
          }
        } catch (err) {
          const msg = cleanExitReason(err instanceof Error ? err.message : String(err));
          if (isNonRetryableError(msg)) {
            setTabs((prev) =>
              prev.map((t) =>
                t.tabId === tabId
                  ? { ...t, exitReason: msg, reconnecting: false, reconnectCancelled: true, reconnectNextInSecs: undefined }
                  : t,
              ),
            );
            return;
          }
          setTabs((prev) => prev.map((t) => (t.tabId === tabId ? { ...t, exitReason: msg } : t)));
          if (!manual) {
            attemptReconnect(tabId, attemptIdx + 1, false);
          } else {
            setTabs((prev) =>
              prev.map((t) => (t.tabId === tabId ? { ...t, reconnecting: false, reconnectNextInSecs: undefined } : t)),
            );
          }
        }
      };

      if (manual) {
        void runNow();
        return;
      }

      const delaySecs = RECONNECT_DELAYS_SECS[attemptIdx];
      let remaining: number = delaySecs;
      setTabs((prev) =>
        prev.map((t) =>
          t.tabId === tabId
            ? {
                ...t,
                reconnecting: true,
                reconnectAttempt: attemptIdx + 1,
                reconnectNextInSecs: remaining,
                reconnectExhausted: false,
                reconnectCancelled: false,
              }
            : t,
        ),
      );
      const tick = window.setInterval(() => {
        remaining = Math.max(0, remaining - 1);
        setTabs((prev) =>
          prev.map((t) => (t.tabId === tabId ? { ...t, reconnectNextInSecs: remaining } : t)),
        );
      }, 1000);
      const timeout = window.setTimeout(() => {
        void runNow();
      }, delaySecs * 1000);
      reconnectTimersRef.current.set(tabId, { timeout, tick });
    };

    (window as unknown as { __easysshReconnect?: typeof attemptReconnect }).__easysshReconnect = attemptReconnect;

    transport
      .onTerminalData((sessionId, data) => {
        const tabId = sessionToTabRef.current.get(sessionId) ?? sessionId;
        writeSystemLine(tabId, data);
      })
      .then((fn) => {
        unData = fn;
      });

    transport
      .onTerminalExit((sessionId, reason) => {
        if (manualClosedSessionsRef.current.has(sessionId)) {
          manualClosedSessionsRef.current.delete(sessionId);
          return;
        }
        const tabId = sessionToTabRef.current.get(sessionId);
        if (!tabId) return;
        const specific = cleanExitReason(reason);
        setTabs((prev) =>
          prev.map((t) =>
            t.tabId === tabId
              ? { ...t, connected: false, exitReason: specific, reconnecting: true, reconnectAttempt: 0 }
              : t,
          ),
        );
        attemptReconnect(tabId, 0, false);
      })
      .then((fn) => {
        unExit = fn;
      });

    transport.onExitRequested(() => {
      void runGracefulExit();
    }).then((fn) => {
      unCloseReq = fn;
    });

    const interval30m = window.setInterval(() => {
      syncNow(buildApiBase(prefsRef.current.syncServerUrl), 'interval').catch(() => {});
    }, 30 * 60 * 1000);

    const onPageHide = () => {
      if (!transport.isDesktop) {
        buildBestEffortKeepaliveSync(buildApiBase(prefsRef.current.syncServerUrl));
      } else {
        transport.syncFlushLocal().catch(() => {});
      }
    };
    const onVisChange = () => {
      if (document.visibilityState === 'hidden') {
        transport.syncFlushLocal().catch(() => {});
      }
    };
    window.addEventListener('pagehide', onPageHide);
    document.addEventListener('visibilitychange', onVisChange);

    return () => {
      unsubAuth();
      unsubSync();
      setOnVaultUpdated(null);
      unsubTheme();
      unData?.();
      unExit?.();
      unCloseReq?.();
      window.clearInterval(interval30m);
      window.removeEventListener('pagehide', onPageHide);
      document.removeEventListener('visibilitychange', onVisChange);
      for (const id of reconnectTimersRef.current.keys()) clearReconnectTimer(id);
    };
  }, [refresh, pushToast, transport, clearReconnectTimer, writeSystemLine, runGracefulExit]);

  const registerWriter = useCallback((tabId: string, fn: ((data: string) => void) | null) => {
    if (fn) {
      writersRef.current.set(tabId, fn);
      const pending = pendingBufRef.current.get(tabId);
      if (pending && pending.length > 0) {
        for (const chunk of pending) fn(chunk);
        pendingBufRef.current.delete(tabId);
      }
    } else {
      writersRef.current.delete(tabId);
    }
  }, []);

  const handleOpenTerminal = useCallback(
    async (profile: ConnectionProfile, trustHostKey = false): Promise<OpenSessionResult> => {
      const res = await transport.openSession(profile.id, 100, 30, trustHostKey);
      if (res.success && res.sessionId) {
        const tabId = crypto.randomUUID();
        sessionToTabRef.current.set(res.sessionId, tabId);
        const tab: TerminalTabSession = {
          tabId,
          sessionId: res.sessionId,
          profile,
          rttMs: res.rttMs,
          connected: true,
        };
        setTabs((prev) => [...prev, tab]);
        setActiveSessionId(res.sessionId);
        setSection('terminal');
        await refresh();
        pushToast(`Connected to ${profile.name} (${res.rttMs ?? 0} ms).`, 'success');
      }
      return res;
    },
    [transport, refresh, pushToast],
  );

  const handleReconnectTab = useCallback((tabId: string) => {
    const fn = (window as unknown as { __easysshReconnect?: (id: string, i: number, m?: boolean) => void }).__easysshReconnect;
    fn?.(tabId, 0, true);
  }, []);

  const handleCancelReconnect = useCallback(
    (tabId: string) => {
      clearReconnectTimer(tabId);
      setTabs((prev) =>
        prev.map((t) =>
          t.tabId === tabId
            ? { ...t, reconnecting: false, reconnectCancelled: true, reconnectNextInSecs: undefined }
            : t,
        ),
      );
    },
    [clearReconnectTimer],
  );

  const handleCloseTab = useCallback(
    async (sessionId: string) => {
      manualClosedSessionsRef.current.add(sessionId);
      const tabId = sessionToTabRef.current.get(sessionId) ?? tabsRef.current.find((t) => t.sessionId === sessionId)?.tabId;
      if (tabId) {
        clearReconnectTimer(tabId);
        writersRef.current.delete(tabId);
        pendingBufRef.current.delete(tabId);
      }
      sessionToTabRef.current.delete(sessionId);
      await transport.closeSession(sessionId).catch(() => {});
      setTabs((prev) => {
        const next = prev.filter((t) => t.sessionId !== sessionId);
        if (activeSessionId === sessionId) {
          setActiveSessionId(next[next.length - 1]?.sessionId ?? null);
        }
        return next;
      });
      syncNow(buildApiBase(prefsRef.current.syncServerUrl), 'disconnect').catch(() => {});
    },
    [transport, activeSessionId, clearReconnectTimer],
  );

  const handleDisconnectProfile = useCallback(
    async (profileId: string) => {
      const matching = tabsRef.current.filter((t) => t.profile.id === profileId);
      for (const tab of matching) {
        manualClosedSessionsRef.current.add(tab.sessionId);
        clearReconnectTimer(tab.tabId);
        writersRef.current.delete(tab.tabId);
        pendingBufRef.current.delete(tab.tabId);
        sessionToTabRef.current.delete(tab.sessionId);
        await transport.closeSession(tab.sessionId).catch(() => {});
      }
      setTabs((prev) => {
        const next = prev.filter((t) => t.profile.id !== profileId);
        if (activeSessionIdRef.current && matching.some((m) => m.sessionId === activeSessionIdRef.current)) {
          setActiveSessionId(next[next.length - 1]?.sessionId ?? null);
        }
        return next;
      });
      pushToast(`Disconnected from ${matching[0]?.profile.name ?? 'host'}.`, 'info');
      syncNow(buildApiBase(prefsRef.current.syncServerUrl), 'disconnect').catch(() => {});
    },
    [transport, clearReconnectTimer, pushToast],
  );

  const handleThemeChange = useCallback(
    async (mode: ThemeMode) => {
      applyTheme(mode);
      const next = { ...prefs, themeMode: mode };
      setPrefs(next);
      await transport.savePreferences(next);
      await transport.setWindowTheme(mode);
      setThemeTick((t) => t + 1);
    },
    [prefs, transport],
  );

  const handleSavePrefs = useCallback(
    async (next: AppPreferences) => {
      setPrefs(next);
      await transport.savePreferences(next);
    },
    [transport],
  );

  const handleRemoveKnownHost = useCallback(
    async (id: string) => {
      await transport.removeKnownHost(id);
      await refresh();
      pushToast(`Removed host key ${id}.`, 'info');
    },
    [transport, refresh, pushToast],
  );

  const navItem = (id: NavSection, label: string, Icon: typeof Server, badge?: string) => (
    <button
      key={id}
      type="button"
      className={`nav-item ${section === id ? 'active' : ''}`}
      onClick={() => setSection(id)}
    >
      <Icon size={16} />
      <span>{label}</span>
      {badge && <span className="nav-badge">{badge}</span>}
    </button>
  );

  const handleConfigurePortableDir = useCallback(
    async (chosenPath: string) => {
      try {
        const nextStatus = await transport.configureDataDir(chosenPath);
        setDataDirStatus(nextStatus);
        await refresh();
        pushToast(`Using portable folder: ${nextStatus.dataDir}`, 'success');
      } catch (err) {
        pushToast(String(err), 'error');
      }
    },
    [transport, refresh, pushToast],
  );

  const handleChangeDataDir = useCallback(async () => {
    const picked = await transport.pickDataDir();
    if (picked) await handleConfigurePortableDir(picked);
  }, [transport, handleConfigurePortableDir]);

  if (dataDirStatus && dataDirStatus.isPortable && !dataDirStatus.configured) {
    return (
      <div
        style={{
          height: '100%',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          padding: 24,
          background: 'var(--bg-canvas)',
        }}
      >
        <div className="settings-section" style={{ width: 'min(540px, 100%)', padding: 28, gap: 16 }}>
          <div className="brand" style={{ fontSize: 18 }}>
            <img src="/favicon.svg" alt="" className="brand-mark" style={{ width: 28, height: 28 }} />
            <span>EasySSH Portable — First Launch</span>
          </div>
          <p style={{ margin: 0, color: 'var(--text-secondary)', fontSize: 13 }}>
            Choose a folder where EasySSH Portable will permanently store your DPAPI-encrypted hosts, SSH keys,
            trusted host keys (TOFU), preferences, and transcripts. This folder path is remembered forever next to
            the executable — <code>%APPDATA%</code> is never used.
          </p>
          <div className="field">
            <label htmlFor="portable-dir-input">Data Folder Path</label>
            <div className="input-with-btn">
              <input
                id="portable-dir-input"
                className="input mono"
                value={portableInput}
                onChange={(e) => setPortableInput(e.target.value)}
                spellCheck={false}
              />
              <button
                type="button"
                className="btn"
                onClick={async () => {
                  const picked = await transport.pickDataDir();
                  if (picked) setPortableInput(picked);
                }}
              >
                <FolderOpen size={15} />
                Browse…
              </button>
            </div>
          </div>
          <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', flexWrap: 'wrap' }}>
            <button
              type="button"
              className="btn"
              onClick={() => handleConfigurePortableDir(dataDirStatus.defaultDir)}
            >
              Use Default ({dataDirStatus.defaultDir.split(/[\\/]/).pop() || 'EasySSH-Data'})
            </button>
            <button
              type="button"
              className="btn btn-primary"
              disabled={!portableInput.trim()}
              onClick={() => handleConfigurePortableDir(portableInput.trim())}
            >
              Save &amp; Launch EasySSH
            </button>
          </div>
          <RecycleBinModal
        open={recycleOpen}
        items={recycleItems}
        onClose={() => setRecycleOpen(false)}
        onRestore={async (item) => {
          if (item.kind === 'profile') await transport.restoreProfile(item.id);
          else await transport.restoreKey(item.id);
          await refresh();
          pushToast(`Restored "${item.name}".`, 'success');
        }}
        onPurge={async (item) => {
          if (item.kind === 'profile') await transport.purgeProfile(item.id);
          else await transport.purgeKey(item.id);
          await refresh();
          pushToast(`Permanently deleted "${item.name}".`, 'info');
        }}
      />

      {syncState.conflict && (() => {
        const c = syncState.conflict!;
        const localTimes = formatConflictTimestampLines(c.localSummary);
        const cloudTimes = formatConflictTimestampLines(c.cloudSummary);
        const apiBase = buildApiBase(prefs.syncServerUrl);
        return (
          <Modal
            open
            title="Sync Conflict — Choose Version to Keep"
            onClose={() => {}}
            width="min(580px, calc(100vw - 32px))"
            footer={
              <>
                <button
                  type="button"
                  className="btn"
                  disabled={conflictBusy}
                  onClick={async () => {
                    setConflictBusy(true);
                    try {
                      await resolveSyncConflict(apiBase, 'cloud');
                      pushToast(`Kept cloud version (v${c.cloudVersion}).`, 'success');
                    } finally {
                      setConflictBusy(false);
                    }
                  }}
                >
                  Keep Cloud Version (v{c.cloudVersion})
                </button>
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={conflictBusy}
                  onClick={async () => {
                    setConflictBusy(true);
                    try {
                      await resolveSyncConflict(apiBase, 'local');
                      pushToast('Kept local version and updated cloud.', 'success');
                    } finally {
                      setConflictBusy(false);
                    }
                  }}
                >
                  Keep Local Version
                </button>
              </>
            }
          >
            <p style={{ margin: 0, fontSize: 13, color: 'var(--text-secondary)' }}>
              Your local vault and cloud vault have different contents (different canonical hashes). Select which
              version to keep:
            </p>
            <div style={{ display: 'grid', gap: 10 }}>
              <div style={{ padding: 12, borderRadius: 10, border: '1px solid var(--border)', background: 'var(--bg-subtle)' }}>
                <strong>Local Version</strong>
                <div style={{ fontSize: 12.5, color: 'var(--text-secondary)', marginTop: 4 }}>
                  {c.localSummary.activeHosts} host(s) · {c.localSummary.activeKeys} key(s) · {c.localSummary.recycleBinCount} in Recycle Bin
                </div>
                <div className="mono" style={{ fontSize: 11.5, marginTop: 6 }}>
                  Saved (current local time): {localTimes.currentLocal}
                </div>
                {localTimes.originalSaved && (
                  <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                    Saved (device timezone): {localTimes.originalSaved}
                  </div>
                )}
              </div>
              <div style={{ padding: 12, borderRadius: 10, border: '1px solid var(--border)', background: 'var(--bg-subtle)' }}>
                <strong>Cloud Version (v{c.cloudVersion})</strong>
                <div style={{ fontSize: 12.5, color: 'var(--text-secondary)', marginTop: 4 }}>
                  {c.cloudSummary.activeHosts} host(s) · {c.cloudSummary.activeKeys} key(s) · {c.cloudSummary.recycleBinCount} in Recycle Bin
                </div>
                <div className="mono" style={{ fontSize: 11.5, marginTop: 6 }}>
                  Uploaded (current local time): {cloudTimes.currentLocal}
                </div>
                {cloudTimes.originalSaved && (
                  <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                    Uploaded (origin timezone): {cloudTimes.originalSaved}
                  </div>
                )}
              </div>
            </div>
          </Modal>
        );
      })()}

      <Modal
        open={exitDialog.open}
        title="Exiting EasySSH"
        onClose={() => {
          if (exitDialog.phase !== 'syncing') {
            setExitDialog((p) => ({ ...p, open: false }));
          }
        }}
        width="min(420px, calc(100vw - 32px))"
        footer={
          exitDialog.phase === 'error' ? (
            <>
              <button
                type="button"
                className="btn"
                onClick={() => setExitDialog((p) => ({ ...p, open: false }))}
              >
                Cancel
              </button>
              <button
                type="button"
                className="btn"
                onClick={() => {
                  if (transport.isDesktop) void transport.confirmAppExit();
                  else setExitDialog((p) => ({ ...p, open: false }));
                }}
              >
                {transport.isDesktop ? 'Exit Anyway' : 'Close'}
              </button>
              <button type="button" className="btn btn-primary" onClick={() => void runGracefulExit()}>
                Retry
              </button>
            </>
          ) : exitDialog.phase === 'done' && !transport.isDesktop ? (
            <button
              type="button"
              className="btn btn-primary"
              onClick={() => setExitDialog((p) => ({ ...p, open: false }))}
            >
              Done
            </button>
          ) : undefined
        }
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          {exitDialog.phase === 'syncing' && <Loader2 size={18} className="spin" />}
          <span style={{ fontSize: 13.5 }}>{exitDialog.message}</span>
        </div>
      </Modal>

      <div className="toast-container" aria-live="polite">
            {toasts.map((t) => (
              <div key={t.id} className={`toast ${t.kind}`}>
                <span>{t.message}</span>
              </div>
            ))}
          </div>
        </div>
      </div>
    );
  }

  if (authChecking) {
    return (
      <div
        style={{
          height: '100%',
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: 'center',
          gap: 12,
          background: 'var(--bg-canvas)',
          color: 'var(--text-secondary)',
          fontSize: 13,
        }}
      >
        <div className="brand" style={{ fontSize: 18 }}>
          <img src="/favicon.svg" alt="" className="brand-mark" style={{ width: 28, height: 28 }} />
          <span>EasySSH</span>
        </div>
        <span>Restoring session…</span>
      </div>
    );
  }

  if (!authState.accessToken && (!offlineMode || hasResetToken)) {
    return (
      <>
        <AccountView
          fullScreenGate
          prefs={prefs}
          onToast={pushToast}
          onVaultRestored={refresh}
          onAuthenticated={() => {
            setOfflineMode(false);
            setSection('hosts');
            refresh().catch(() => {});
          }}
          onContinueOffline={
            transport.isDesktop
              ? () => {
                  setOfflineMode(true);
                  setSection('hosts');
                }
              : undefined
          }
        />
        <RecycleBinModal
        open={recycleOpen}
        items={recycleItems}
        onClose={() => setRecycleOpen(false)}
        onRestore={async (item) => {
          if (item.kind === 'profile') await transport.restoreProfile(item.id);
          else await transport.restoreKey(item.id);
          await refresh();
          pushToast(`Restored "${item.name}".`, 'success');
        }}
        onPurge={async (item) => {
          if (item.kind === 'profile') await transport.purgeProfile(item.id);
          else await transport.purgeKey(item.id);
          await refresh();
          pushToast(`Permanently deleted "${item.name}".`, 'info');
        }}
      />

      {syncState.conflict && (() => {
        const c = syncState.conflict!;
        const localTimes = formatConflictTimestampLines(c.localSummary);
        const cloudTimes = formatConflictTimestampLines(c.cloudSummary);
        const apiBase = buildApiBase(prefs.syncServerUrl);
        return (
          <Modal
            open
            title="Sync Conflict — Choose Version to Keep"
            onClose={() => {}}
            width="min(580px, calc(100vw - 32px))"
            footer={
              <>
                <button
                  type="button"
                  className="btn"
                  disabled={conflictBusy}
                  onClick={async () => {
                    setConflictBusy(true);
                    try {
                      await resolveSyncConflict(apiBase, 'cloud');
                      pushToast(`Kept cloud version (v${c.cloudVersion}).`, 'success');
                    } finally {
                      setConflictBusy(false);
                    }
                  }}
                >
                  Keep Cloud Version (v{c.cloudVersion})
                </button>
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={conflictBusy}
                  onClick={async () => {
                    setConflictBusy(true);
                    try {
                      await resolveSyncConflict(apiBase, 'local');
                      pushToast('Kept local version and updated cloud.', 'success');
                    } finally {
                      setConflictBusy(false);
                    }
                  }}
                >
                  Keep Local Version
                </button>
              </>
            }
          >
            <p style={{ margin: 0, fontSize: 13, color: 'var(--text-secondary)' }}>
              Your local vault and cloud vault have different contents (different canonical hashes). Select which
              version to keep:
            </p>
            <div style={{ display: 'grid', gap: 10 }}>
              <div style={{ padding: 12, borderRadius: 10, border: '1px solid var(--border)', background: 'var(--bg-subtle)' }}>
                <strong>Local Version</strong>
                <div style={{ fontSize: 12.5, color: 'var(--text-secondary)', marginTop: 4 }}>
                  {c.localSummary.activeHosts} host(s) · {c.localSummary.activeKeys} key(s) · {c.localSummary.recycleBinCount} in Recycle Bin
                </div>
                <div className="mono" style={{ fontSize: 11.5, marginTop: 6 }}>
                  Saved (current local time): {localTimes.currentLocal}
                </div>
                {localTimes.originalSaved && (
                  <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                    Saved (device timezone): {localTimes.originalSaved}
                  </div>
                )}
              </div>
              <div style={{ padding: 12, borderRadius: 10, border: '1px solid var(--border)', background: 'var(--bg-subtle)' }}>
                <strong>Cloud Version (v{c.cloudVersion})</strong>
                <div style={{ fontSize: 12.5, color: 'var(--text-secondary)', marginTop: 4 }}>
                  {c.cloudSummary.activeHosts} host(s) · {c.cloudSummary.activeKeys} key(s) · {c.cloudSummary.recycleBinCount} in Recycle Bin
                </div>
                <div className="mono" style={{ fontSize: 11.5, marginTop: 6 }}>
                  Uploaded (current local time): {cloudTimes.currentLocal}
                </div>
                {cloudTimes.originalSaved && (
                  <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                    Uploaded (origin timezone): {cloudTimes.originalSaved}
                  </div>
                )}
              </div>
            </div>
          </Modal>
        );
      })()}

      <Modal
        open={exitDialog.open}
        title="Exiting EasySSH"
        onClose={() => {
          if (exitDialog.phase !== 'syncing') {
            setExitDialog((p) => ({ ...p, open: false }));
          }
        }}
        width="min(420px, calc(100vw - 32px))"
        footer={
          exitDialog.phase === 'error' ? (
            <>
              <button
                type="button"
                className="btn"
                onClick={() => setExitDialog((p) => ({ ...p, open: false }))}
              >
                Cancel
              </button>
              <button
                type="button"
                className="btn"
                onClick={() => {
                  if (transport.isDesktop) void transport.confirmAppExit();
                  else setExitDialog((p) => ({ ...p, open: false }));
                }}
              >
                {transport.isDesktop ? 'Exit Anyway' : 'Close'}
              </button>
              <button type="button" className="btn btn-primary" onClick={() => void runGracefulExit()}>
                Retry
              </button>
            </>
          ) : exitDialog.phase === 'done' && !transport.isDesktop ? (
            <button
              type="button"
              className="btn btn-primary"
              onClick={() => setExitDialog((p) => ({ ...p, open: false }))}
            >
              Done
            </button>
          ) : undefined
        }
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          {exitDialog.phase === 'syncing' && <Loader2 size={18} className="spin" />}
          <span style={{ fontSize: 13.5 }}>{exitDialog.message}</span>
        </div>
      </Modal>

      <div className="toast-container" aria-live="polite">
          {toasts.map((t) => (
            <div key={t.id} className={`toast ${t.kind}`}>
              <span>{t.message}</span>
            </div>
          ))}
        </div>
      </>
    );
  }

  if (authState.accessToken && authState.user?.deletionScheduledAt) {
    return (
      <>
        <AccountDeletionScreen
          apiBase={buildApiBase(prefs.syncServerUrl)}
          user={authState.user}
          onToast={pushToast}
          onRestored={() => {
            refresh().catch(() => {});
            syncNow(buildApiBase(prefs.syncServerUrl), 'launch').catch(() => {});
          }}
        />
        <div className="toast-container" aria-live="polite">
          {toasts.map((t) => (
            <div key={t.id} className={`toast ${t.kind}`}>
              <span>{t.message}</span>
            </div>
          ))}
        </div>
      </>
    );
  }

  return (
    <div className="app-shell">
      <header className="topbar">
        <div className="brand">
          <img src="/favicon.svg" alt="" className="brand-mark" />
          <span>EasySSH</span>
          <span className={`mode-pill ${transport.isDesktop ? '' : 'relay'}`}>
            <Shield size={11} />
            {transport.isDesktop ? 'Direct TCP' : 'Web Relay'}
          </span>
        </div>
        <div className="topbar-right">
          {authState.accessToken && (
            <button
              type="button"
              className="btn btn-ghost btn-sm"
              title={syncState.lastSyncedAtUtc ? `Last synced: ${new Date(syncState.lastSyncedAtUtc).toLocaleString()}` : 'Sync cloud vault'}
              onClick={() => syncNow(buildApiBase(prefs.syncServerUrl), 'manual')}
            >
              <RefreshCw size={12} className={syncState.stage === 'syncing' ? 'spin' : undefined} />
              <span>
                {syncState.stage === 'syncing'
                  ? 'Syncing…'
                  : syncState.stage === 'conflict'
                    ? 'Conflict'
                    : syncState.stage === 'error'
                      ? 'Sync Error'
                      : 'Synced'}
              </span>
            </button>
          )}
          <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
            <Lock size={12} style={{ verticalAlign: -2, marginRight: 4 }} />
            Zero telemetry
          </span>
        </div>
      </header>

      <nav className="sidebar" aria-label="Primary navigation">
        <div className="nav-group-label">Workspace</div>
        {navItem('hosts', 'Hosts', Server, String(profiles.length))}
        {navItem('terminal', 'Terminal', Terminal, tabs.length > 0 ? String(tabs.length) : undefined)}
        {navItem('sftp', 'SFTP Files', FolderOpen)}

        <div className="nav-group-label">Operations</div>
        {navItem('monitor', 'Monitor', Activity)}
        {navItem('containers', 'Containers', Box)}
        {navItem('tunnels', 'Tunnels & XRDP', Network)}
        {navItem('snippets', 'Snippets', FileCode2)}

        <div className="nav-group-label">Security</div>
        {navItem('keys', 'SSH Keys', KeyRound, String(keys.length))}
        <button
          type="button"
          className="nav-item"
          onClick={() => setRecycleOpen(true)}
        >
          <Trash2 size={16} />
          <span>Recycle Bin</span>
          {recycleItems.length > 0 && <span className="nav-badge">{recycleItems.length}</span>}
        </button>

        <div className="sidebar-footer">
          {navItem('account', 'Account & Sync', UserCircle2)}
          {navItem('settings', 'Settings', Settings)}
          <button type="button" className="nav-item" onClick={() => void runGracefulExit()}>
            <Power size={16} />
            <span>Exit &amp; Sync</span>
          </button>
        </div>
      </nav>

      <main className="main-content">
        {section === 'hosts' && (
          <HostsView
            profiles={profiles}
            keys={keys}
            tabs={tabs}
            recycleCount={recycleItems.length}
            onRefresh={refresh}
            onOpenTerminal={handleOpenTerminal}
            onDisconnectProfile={handleDisconnectProfile}
            onOpenRecycleBin={() => setRecycleOpen(true)}
            onToast={pushToast}
          />
        )}
        <div style={{ display: section === 'terminal' ? 'flex' : 'none', flexDirection: 'column', flex: 1, minHeight: 0 }}>
          <TerminalView
            tabs={tabs}
            activeSessionId={activeSessionId}
            profiles={profiles}
            themeMode={prefs.themeMode}
            scrollbackLines={prefs.scrollbackLines}
            sftpPollSecs={prefs.sftpPollSecs}
            onSelectTab={setActiveSessionId}
            onCloseTab={handleCloseTab}
            onReconnectTab={handleReconnectTab}
            onCancelReconnect={handleCancelReconnect}
            onOpenProfile={(p) => {
              handleOpenTerminal(p, false).then((res) => {
                if (!res.success) {
                  setSection('hosts');
                  pushToast(res.error || 'Connection failed', 'error');
                }
              });
            }}
            onRegisterWriter={registerWriter}
            onToast={pushToast}
          />
        </div>
        {section === 'sftp' && (
          <SftpView
            session={tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0] ?? null}
            pollSecs={prefs.sftpPollSecs}
            onToast={pushToast}
          />
        )}
        {section === 'monitor' && (
          <MonitorView
            session={tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0] ?? null}
            defaultIntervalSecs={prefs.monitorIntervalSecs}
            onToast={pushToast}
          />
        )}
        {section === 'containers' && (
          <ContainersView
            session={tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0] ?? null}
            onExecInTerminal={(cmd) => {
              const cur = tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0];
              if (cur?.connected) {
                transport.terminalWrite(cur.sessionId, cmd).catch(() => {});
                setSection('terminal');
              }
            }}
            onToast={pushToast}
          />
        )}
        {section === 'tunnels' && (
          <TunnelsView
            session={tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0] ?? null}
            onToast={pushToast}
          />
        )}
        {section === 'snippets' && (
          <SnippetsView
            session={tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0] ?? null}
            onSendToTerminal={(txt) => {
              const cur = tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0];
              if (cur?.connected) {
                transport.terminalWrite(cur.sessionId, txt).catch(() => {});
                setSection('terminal');
              }
            }}
            onToast={pushToast}
          />
        )}
        {section === 'keys' && (
          <KeysView
            keys={keys}
            profiles={profiles}
            recycleCount={recycleItems.length}
            onRefresh={refresh}
            onOpenRecycleBin={() => setRecycleOpen(true)}
            onToast={pushToast}
          />
        )}
        {section === 'account' && (
          <AccountView
            prefs={prefs}
            recycleCount={recycleItems.length}
            onOpenRecycleBin={() => setRecycleOpen(true)}
            onToast={pushToast}
            onVaultRestored={refresh}
          />
        )}
        {section === 'settings' && (
          <SettingsView
            prefs={prefs}
            knownHosts={knownHosts}
            dataDirStatus={dataDirStatus}
            onChangeDataDir={handleChangeDataDir}
            onSavePrefs={handleSavePrefs}
            onRemoveKnownHost={handleRemoveKnownHost}
            onThemeChange={handleThemeChange}
          />
        )}
      </main>

      <RecycleBinModal
        open={recycleOpen}
        items={recycleItems}
        onClose={() => setRecycleOpen(false)}
        onRestore={async (item) => {
          if (item.kind === 'profile') await transport.restoreProfile(item.id);
          else await transport.restoreKey(item.id);
          await refresh();
          pushToast(`Restored "${item.name}".`, 'success');
        }}
        onPurge={async (item) => {
          if (item.kind === 'profile') await transport.purgeProfile(item.id);
          else await transport.purgeKey(item.id);
          await refresh();
          pushToast(`Permanently deleted "${item.name}".`, 'info');
        }}
      />

      {syncState.conflict && (() => {
        const c = syncState.conflict!;
        const localTimes = formatConflictTimestampLines(c.localSummary);
        const cloudTimes = formatConflictTimestampLines(c.cloudSummary);
        const apiBase = buildApiBase(prefs.syncServerUrl);
        return (
          <Modal
            open
            title="Sync Conflict — Choose Version to Keep"
            onClose={() => {}}
            width="min(580px, calc(100vw - 32px))"
            footer={
              <>
                <button
                  type="button"
                  className="btn"
                  disabled={conflictBusy}
                  onClick={async () => {
                    setConflictBusy(true);
                    try {
                      await resolveSyncConflict(apiBase, 'cloud');
                      pushToast(`Kept cloud version (v${c.cloudVersion}).`, 'success');
                    } finally {
                      setConflictBusy(false);
                    }
                  }}
                >
                  Keep Cloud Version (v{c.cloudVersion})
                </button>
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={conflictBusy}
                  onClick={async () => {
                    setConflictBusy(true);
                    try {
                      await resolveSyncConflict(apiBase, 'local');
                      pushToast('Kept local version and updated cloud.', 'success');
                    } finally {
                      setConflictBusy(false);
                    }
                  }}
                >
                  Keep Local Version
                </button>
              </>
            }
          >
            <p style={{ margin: 0, fontSize: 13, color: 'var(--text-secondary)' }}>
              Your local vault and cloud vault have different contents (different canonical hashes). Select which
              version to keep:
            </p>
            <div style={{ display: 'grid', gap: 10 }}>
              <div style={{ padding: 12, borderRadius: 10, border: '1px solid var(--border)', background: 'var(--bg-subtle)' }}>
                <strong>Local Version</strong>
                <div style={{ fontSize: 12.5, color: 'var(--text-secondary)', marginTop: 4 }}>
                  {c.localSummary.activeHosts} host(s) · {c.localSummary.activeKeys} key(s) · {c.localSummary.recycleBinCount} in Recycle Bin
                </div>
                <div className="mono" style={{ fontSize: 11.5, marginTop: 6 }}>
                  Saved (current local time): {localTimes.currentLocal}
                </div>
                {localTimes.originalSaved && (
                  <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                    Saved (device timezone): {localTimes.originalSaved}
                  </div>
                )}
              </div>
              <div style={{ padding: 12, borderRadius: 10, border: '1px solid var(--border)', background: 'var(--bg-subtle)' }}>
                <strong>Cloud Version (v{c.cloudVersion})</strong>
                <div style={{ fontSize: 12.5, color: 'var(--text-secondary)', marginTop: 4 }}>
                  {c.cloudSummary.activeHosts} host(s) · {c.cloudSummary.activeKeys} key(s) · {c.cloudSummary.recycleBinCount} in Recycle Bin
                </div>
                <div className="mono" style={{ fontSize: 11.5, marginTop: 6 }}>
                  Uploaded (current local time): {cloudTimes.currentLocal}
                </div>
                {cloudTimes.originalSaved && (
                  <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
                    Uploaded (origin timezone): {cloudTimes.originalSaved}
                  </div>
                )}
              </div>
            </div>
          </Modal>
        );
      })()}

      <Modal
        open={exitDialog.open}
        title="Exiting EasySSH"
        onClose={() => {
          if (exitDialog.phase !== 'syncing') {
            setExitDialog((p) => ({ ...p, open: false }));
          }
        }}
        width="min(420px, calc(100vw - 32px))"
        footer={
          exitDialog.phase === 'error' ? (
            <>
              <button
                type="button"
                className="btn"
                onClick={() => setExitDialog((p) => ({ ...p, open: false }))}
              >
                Cancel
              </button>
              <button
                type="button"
                className="btn"
                onClick={() => {
                  if (transport.isDesktop) void transport.confirmAppExit();
                  else setExitDialog((p) => ({ ...p, open: false }));
                }}
              >
                {transport.isDesktop ? 'Exit Anyway' : 'Close'}
              </button>
              <button type="button" className="btn btn-primary" onClick={() => void runGracefulExit()}>
                Retry
              </button>
            </>
          ) : exitDialog.phase === 'done' && !transport.isDesktop ? (
            <button
              type="button"
              className="btn btn-primary"
              onClick={() => setExitDialog((p) => ({ ...p, open: false }))}
            >
              Done
            </button>
          ) : undefined
        }
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          {exitDialog.phase === 'syncing' && <Loader2 size={18} className="spin" />}
          <span style={{ fontSize: 13.5 }}>{exitDialog.message}</span>
        </div>
      </Modal>

      <div className="toast-container" aria-live="polite">
        {toasts.map((t) => (
          <div key={t.id} className={`toast ${t.kind}`}>
            <span>{t.message}</span>
          </div>
        ))}
      </div>
    </div>
  );
}
