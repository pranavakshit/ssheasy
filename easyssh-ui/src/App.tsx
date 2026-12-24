import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Activity,
  Box,
  FolderOpen,
  KeyRound,
  Lock,
  Network,
  Server,
  Settings,
  Terminal,
  FileCode2,
  UserCircle2,
  Shield,
} from 'lucide-react';
import { applyTheme, getStoredTheme, subscribeThemeChanges } from './platform/theme';
import { getTransport } from './platform/transport';
import type {
  AppPreferences,
  ConnectionProfile,
  KnownHostEntry,
  NavSection,
  OpenSessionResult,
  StoredKeySummary,
  TerminalTabSession,
  ThemeMode,
} from './platform/types';
import { HostsView } from './views/HostsView';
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

const PHASE_COPY: Partial<Record<NavSection, { title: string; phase: string; desc: string }>> = {
  account: {
    title: 'Account & Encrypted Sync',
    phase: 'Phase 7',
    desc: 'Dual-mode encrypted backups (Easy Recovery ↔ Zero-Knowledge), optional TOTP 2FA, device management, export, and hard delete.',
  },
};

export function App() {
  const transport = getTransport();
  const [section, setSection] = useState<NavSection>('hosts');
  const [profiles, setProfiles] = useState<ConnectionProfile[]>([]);
  const [keys, setKeys] = useState<StoredKeySummary[]>([]);
  const [knownHosts, setKnownHosts] = useState<KnownHostEntry[]>([]);
  const [prefs, setPrefs] = useState<AppPreferences>(DEFAULT_PREFS);
  const [toasts, setToasts] = useState<Toast[]>([]);
  const [, setThemeTick] = useState(0);

  const [tabs, setTabs] = useState<TerminalTabSession[]>([]);
  const [activeSessionId, setActiveSessionId] = useState<string | null>(null);
  const writersRef = useRef<Map<string, (data: string) => void>>(new Map());
  const pendingBufRef = useRef<Map<string, string[]>>(new Map());

  const pushToast = useCallback((message: string, kind: 'info' | 'success' | 'error' = 'info') => {
    const id = Date.now() + Math.random();
    setToasts((prev) => [...prev.slice(-3), { id, message, kind }]);
    window.setTimeout(() => {
      setToasts((prev) => prev.filter((t) => t.id !== id));
    }, 4500);
  }, []);

  const refresh = useCallback(async () => {
    const [p, k, kh, pr] = await Promise.all([
      transport.listProfiles(),
      transport.listKeys(),
      transport.listKnownHosts(),
      transport.getPreferences(),
    ]);
    setProfiles(p);
    setKeys(k);
    setKnownHosts(kh);
    setPrefs({ ...pr, themeMode: pr.themeMode || getStoredTheme() });
  }, [transport]);

  useEffect(() => {
    refresh().catch((e) => pushToast(String(e), 'error'));
    const unsubTheme = subscribeThemeChanges(() => setThemeTick((t) => t + 1));

    let unData: (() => void) | null = null;
    let unExit: (() => void) | null = null;

    transport
      .onTerminalData((sessionId, data) => {
        const writer = writersRef.current.get(sessionId);
        if (writer) {
          writer(data);
        } else {
          const buf = pendingBufRef.current.get(sessionId) ?? [];
          buf.push(data);
          pendingBufRef.current.set(sessionId, buf);
        }
      })
      .then((fn) => {
        unData = fn;
      });

    transport
      .onTerminalExit((sessionId, reason) => {
        setTabs((prev) =>
          prev.map((t) => (t.sessionId === sessionId ? { ...t, connected: false, exitReason: reason } : t)),
        );
      })
      .then((fn) => {
        unExit = fn;
      });

    return () => {
      unsubTheme();
      unData?.();
      unExit?.();
    };
  }, [refresh, pushToast, transport]);

  const registerWriter = useCallback((sessionId: string, fn: ((data: string) => void) | null) => {
    if (fn) {
      writersRef.current.set(sessionId, fn);
      const pending = pendingBufRef.current.get(sessionId);
      if (pending && pending.length > 0) {
        for (const chunk of pending) fn(chunk);
        pendingBufRef.current.delete(sessionId);
      }
    } else {
      writersRef.current.delete(sessionId);
    }
  }, []);

  const handleOpenTerminal = useCallback(
    async (profile: ConnectionProfile, trustHostKey = false): Promise<OpenSessionResult> => {
      const res = await transport.openSession(profile.id, 100, 30, trustHostKey);
      if (res.success && res.sessionId) {
        const tab: TerminalTabSession = {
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

  const handleCloseTab = useCallback(
    async (sessionId: string) => {
      await transport.closeSession(sessionId).catch(() => {});
      writersRef.current.delete(sessionId);
      pendingBufRef.current.delete(sessionId);
      setTabs((prev) => {
        const next = prev.filter((t) => t.sessionId !== sessionId);
        if (activeSessionId === sessionId) {
          setActiveSessionId(next[next.length - 1]?.sessionId ?? null);
        }
        return next;
      });
    },
    [transport, activeSessionId],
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

  const placeholder = PHASE_COPY[section];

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

        <div className="sidebar-footer">
          {navItem('account', 'Account & Sync', UserCircle2)}
          {navItem('settings', 'Settings', Settings)}
        </div>
      </nav>

      <main className="main-content">
        {section === 'hosts' && (
          <HostsView
            profiles={profiles}
            keys={keys}
            onRefresh={refresh}
            onOpenTerminal={handleOpenTerminal}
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
          <KeysView keys={keys} profiles={profiles} onRefresh={refresh} onToast={pushToast} />
        )}
        {section === 'settings' && (
          <SettingsView
            prefs={prefs}
            knownHosts={knownHosts}
            onSavePrefs={handleSavePrefs}
            onRemoveKnownHost={handleRemoveKnownHost}
            onThemeChange={handleThemeChange}
          />
        )}
        {placeholder && (
          <div className="page-scroll">
            <div className="empty-state" style={{ marginTop: 40 }}>
              <span className="badge badge-accent">{placeholder.phase}</span>
              <h1 className="page-title">{placeholder.title}</h1>
              <p style={{ maxWidth: 460, margin: 0 }}>{placeholder.desc}</p>
            </div>
          </div>
        )}
      </main>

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
