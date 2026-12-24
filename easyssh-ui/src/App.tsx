import { useCallback, useEffect, useState } from 'react';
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
  StoredKeySummary,
  ThemeMode,
} from './platform/types';
import { HostsView } from './views/HostsView';
import { KeysView } from './views/KeysView';
import { SettingsView } from './views/SettingsView';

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
  terminal: {
    title: 'Terminal',
    phase: 'Phase 2',
    desc: 'Native xterm-256color PTY tabs, Split View, search (Ctrl+Shift+F), broadcast input, diagnostics, and Wake-on-LAN.',
  },
  sftp: {
    title: 'SFTP File Explorer',
    phase: 'Phase 3',
    desc: 'Real-time 3s auto-refresh file manager, drag-and-drop uploads, chmod editor, inline remote text editor, and transfer bar.',
  },
  monitor: {
    title: 'Server Monitor',
    phase: 'Phase 4',
    desc: 'Live CPU/per-core sparklines, RAM/Swap, Disk, Network RX/TX, Listening Ports, GPU, Processes, Systemd, and Security Posture.',
  },
  containers: {
    title: 'Containers',
    phase: 'Phase 5',
    desc: 'Docker & Podman management with dedicated Start / Stop / Restart buttons, Logs, Inspect, Shell, Compose Stacks, Images & Volumes.',
  },
  tunnels: {
    title: 'Tunnels & XRDP',
    phase: 'Phase 6',
    desc: 'Saved Local (-L), Remote (-R), and SOCKS5 (-D) port forwards, power actions with PROD gates, and XRDP remote desktop.',
  },
  snippets: {
    title: 'Command Snippets',
    phase: 'Phase 6',
    desc: 'Grouped reusable commands with one-click insert or execute.',
  },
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
    return subscribeThemeChanges(() => setThemeTick((t) => t + 1));
  }, [refresh, pushToast]);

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
        {navItem('terminal', 'Terminal', Terminal)}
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
          <HostsView profiles={profiles} keys={keys} onRefresh={refresh} onToast={pushToast} />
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
