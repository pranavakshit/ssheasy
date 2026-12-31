import React, { useMemo, useRef, useState } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  Eye,
  EyeOff,
  FileUp,
  KeyRound,
  Loader2,
  Pencil,
  Plug,
  Plus,
  Power,
  Search,
  Server,
  ShieldAlert,
  Stethoscope,
  Trash2,
  XCircle,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { EnvTagDropdown } from '../components/EnvTagDropdown';
import { Modal } from '../components/Modal';
import { SkeletonBox, SkeletonCard, SkeletonRegion } from '../components/Skeleton';
import type {
  AuthMethod,
  ConnectionProfile,
  CustomEnvTag,
  CustomTagColor,
  DiagnosticsResult,
  EnvTag,
  OpenSessionResult,
  RemoteDesktopPrefs,
  StoredKeySummary,
  TerminalTabSession,
} from '../platform/types';
import { getTransport } from '../platform/transport';

interface HostsViewProps {
  profiles: ConnectionProfile[];
  keys: StoredKeySummary[];
  tabs?: TerminalTabSession[];
  customTags?: CustomEnvTag[];
  loading?: boolean;
  recycleCount?: number;
  onRefresh: () => Promise<void>;
  onAddCustomTag?: (name: string, color: CustomTagColor) => Promise<void>;
  onDeleteCustomTag?: (name: string) => Promise<void>;
  onOpenTerminal: (profile: ConnectionProfile, trustHostKey?: boolean) => Promise<OpenSessionResult>;
  onDisconnectProfile?: (profileId: string) => Promise<void>;
  onOpenRecycleBin?: () => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

type SortKey = 'lastConnected' | 'name' | 'group';

const DEFAULT_RD_PREFS: RemoteDesktopPrefs = {
  protocol: 'auto',
  defaultViewer: 'builtin',
  audio: true,
  mic: false,
  clipboard: true,
  driveShare: false,
  dynamicResize: true,
  multiMon: false,
  viewOnly: false,
  quality: 'balanced',
  keepScreenAwake: false,
  orientation: 'auto',
};

function blankProfile(): ConnectionProfile {
  return {
    id: '',
    name: '',
    host: '',
    port: 22,
    username: 'ubuntu',
    authMethod: 'private_key',
    group: '',
    envTag: 'none',
    notes: '',
    jumpHostId: null,
    useSudoForOps: false,
    keyId: null,
    privateKeyPath: '',
    macAddress: null,
    keepXrdpRunning: false,
    remoteDesktop: { ...DEFAULT_RD_PREFS },
    lastConnected: null,
    updatedAt: new Date().toISOString(),
    deleted: false,
  };
}

export function HostsView({
  profiles,
  keys,
  tabs = [],
  customTags = [],
  loading = false,
  recycleCount = 0,
  onRefresh,
  onAddCustomTag,
  onDeleteCustomTag,
  onOpenTerminal,
  onDisconnectProfile,
  onOpenRecycleBin,
  onToast,
}: HostsViewProps) {
  const transport = getTransport();
  const [search, setSearch] = useState('');
  const [groupFilter, setGroupFilter] = useState<string>('ALL');
  const [envFilter, setEnvFilter] = useState<EnvTag | 'ALL'>('ALL');
  const [sortKey, setSortKey] = useState<SortKey>('lastConnected');

  const [editorOpen, setEditorOpen] = useState(false);
  const [draft, setDraft] = useState<ConnectionProfile>(blankProfile());
  const [password, setPassword] = useState('');
  const [passphrase, setPassphrase] = useState('');
  const [showPass, setShowPass] = useState(false);
  const [showPassphrase, setShowPassphrase] = useState(false);
  const [saving, setSaving] = useState(false);

  const [deleteTarget, setDeleteTarget] = useState<ConnectionProfile | null>(null);
  const [deleteConfirmName, setDeleteConfirmName] = useState('');

  const [connectTarget, setConnectTarget] = useState<ConnectionProfile | null>(null);
  const [connectResult, setConnectResult] = useState<OpenSessionResult | null>(null);
  const [connecting, setConnecting] = useState(false);

  const [diagTarget, setDiagTarget] = useState<ConnectionProfile | null>(null);
  const [diagResult, setDiagResult] = useState<DiagnosticsResult | null>(null);
  const [diagBusy, setDiagBusy] = useState(false);

  const fileInputRef = useRef<HTMLInputElement>(null);

  const groups = useMemo(() => {
    const set = new Set<string>();
    profiles.forEach((p) => {
      if (p.group.trim()) set.add(p.group.trim());
    });
    return [...set].sort();
  }, [profiles]);

  const tagHostCounts = useMemo(() => {
    const counts: Record<string, number> = {};
    for (const p of profiles) {
      const k = (p.envTag || 'none').toLowerCase();
      counts[k] = (counts[k] ?? 0) + 1;
    }
    return counts;
  }, [profiles]);

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    return profiles
      .filter((p) => (groupFilter === 'ALL' ? true : p.group === groupFilter))
      .filter((p) => (envFilter === 'ALL' ? true : (p.envTag || 'none').toLowerCase() === envFilter.toLowerCase()))
      .filter((p) => {
        if (!q) return true;
        return (
          p.name.toLowerCase().includes(q) ||
          p.host.toLowerCase().includes(q) ||
          p.username.toLowerCase().includes(q) ||
          p.group.toLowerCase().includes(q) ||
          p.notes.toLowerCase().includes(q)
        );
      })
      .sort((a, b) => {
        if (sortKey === 'name') return a.name.localeCompare(b.name);
        if (sortKey === 'group') return a.group.localeCompare(b.group) || a.name.localeCompare(b.name);
        return (b.lastConnected || '').localeCompare(a.lastConnected || '') || a.name.localeCompare(b.name);
      });
  }, [profiles, groupFilter, envFilter, search, sortKey]);

  const openCreate = () => {
    setDraft(blankProfile());
    setPassword('');
    setPassphrase('');
    setShowPass(false);
    setShowPassphrase(false);
    setEditorOpen(true);
  };

  const openEdit = (p: ConnectionProfile) => {
    setDraft({ ...p });
    setPassword('');
    setPassphrase('');
    setShowPass(false);
    setShowPassphrase(false);
    setEditorOpen(true);
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!draft.name.trim() || !draft.host.trim() || !draft.username.trim()) {
      onToast('Name, host, and username are required.', 'error');
      return;
    }
    if (draft.port < 1 || draft.port > 65535) {
      onToast('Port must be between 1 and 65535.', 'error');
      return;
    }
    setSaving(true);
    try {
      await transport.saveProfile({
        profile: {
          ...draft,
          name: draft.name.trim(),
          host: draft.host.trim(),
          username: draft.username.trim(),
          group: draft.group.trim(),
          notes: draft.notes.trim(),
          macAddress: draft.macAddress?.trim() || null,
        },
        password: password || undefined,
        passphrase: passphrase || undefined,
      });
      setEditorOpen(false);
      await onRefresh();
      onToast(draft.id ? 'Profile updated.' : 'Profile created.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async () => {
    if (!deleteTarget) return;
    if (deleteTarget.envTag === 'prod' && deleteConfirmName !== deleteTarget.host) {
      onToast(`Type "${deleteTarget.host}" to confirm deleting a PROD host.`, 'error');
      return;
    }
    try {
      await transport.deleteProfile(deleteTarget.id);
      setDeleteTarget(null);
      setDeleteConfirmName('');
      await onRefresh();
      onToast(`Deleted "${deleteTarget.name}".`, 'success');
    } catch (err) {
      onToast(String(err), 'error');
    }
  };

  const handleImportClick = async () => {
    if (transport.isDesktop) {
      try {
        const imported = await transport.importSshConfig();
        await onRefresh();
        onToast(`Imported ${imported.length} host(s) from ~/.ssh/config.`, 'success');
      } catch (err) {
        onToast(String(err), 'error');
      }
    } else {
      fileInputRef.current?.click();
    }
  };

  const handleImportFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    try {
      const text = await file.text();
      const imported = await transport.importSshConfig(text);
      await onRefresh();
      onToast(`Imported ${imported.length} host(s) from ${file.name}.`, 'success');
    } catch (err) {
      onToast(String(err), 'error');
    }
  };

  const runConnect = async (profile: ConnectionProfile, trustHostKey = false) => {
    setConnectTarget(profile);
    setConnecting(true);
    if (!trustHostKey) setConnectResult(null);
    try {
      const res = await onOpenTerminal(profile, trustHostKey);
      setConnectResult(res);
      if (res.success) {
        setConnectTarget(null);
        setConnectResult(null);
      }
    } catch (err) {
      setConnectResult({
        success: false,
        profileId: profile.id,
        steps: [],
        error: String(err),
      });
    } finally {
      setConnecting(false);
    }
  };

  const runDiagnostics = async (profile: ConnectionProfile) => {
    setDiagTarget(profile);
    setDiagBusy(true);
    setDiagResult(null);
    try {
      const res = await transport.diagnoseHost(profile.host, profile.port);
      setDiagResult(res);
    } catch (err) {
      setDiagResult({
        host: profile.host,
        port: profile.port,
        tcpReachable: false,
        error: String(err),
      });
    } finally {
      setDiagBusy(false);
    }
  };

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title">Hosts &amp; Profiles</h1>
          <p className="page-subtitle">
            {profiles.length} saved host{profiles.length === 1 ? '' : 's'} ·{' '}
            {transport.isDesktop
              ? 'Credentials encrypted via Windows DPAPI'
              : 'In-memory Web session vault (zero browser storage egress)'}
          </p>
        </div>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <input
            ref={fileInputRef}
            type="file"
            accept="*/*"
            hidden
            onChange={handleImportFile}
          />
          {onOpenRecycleBin && (
            <button type="button" className="btn" onClick={onOpenRecycleBin}>
              <Trash2 size={15} />
              Recycle Bin{recycleCount > 0 ? ` (${recycleCount})` : ''}
            </button>
          )}
          <button type="button" className="btn" onClick={handleImportClick}>
            <FileUp size={15} />
            Import SSH config
          </button>
          <button type="button" className="btn btn-primary" onClick={openCreate}>
            <Plus size={15} />
            New Host
          </button>
        </div>
      </div>

      <div className="toolbar">
        <div className="search-wrap">
          <Search size={15} />
          <input
            type="search"
            className="input"
            placeholder="Search name, host, user, group, notes..."
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            aria-label="Search hosts"
          />
        </div>
        <select
          className="select"
          style={{ width: 'auto' }}
          value={envFilter}
          onChange={(e) => setEnvFilter(e.target.value as EnvTag | 'ALL')}
          aria-label="Filter by environment"
        >
          <option value="ALL">All Envs</option>
          <option value="none">NONE</option>
          <option value="prod">PROD</option>
          <option value="staging">STAGING</option>
          <option value="dev">DEV</option>
          {customTags.map((t) => (
            <option key={t.name} value={t.name}>
              {t.name.toUpperCase()}
            </option>
          ))}
        </select>
        <select
          className="select"
          style={{ width: 'auto' }}
          value={sortKey}
          onChange={(e) => setSortKey(e.target.value as SortKey)}
          aria-label="Sort hosts"
        >
          <option value="lastConnected">Sort: Recent</option>
          <option value="name">Sort: Name</option>
          <option value="group">Sort: Group</option>
        </select>
      </div>

      {groups.length > 0 && (
        <div className="chip-row" style={{ marginBottom: 14 }}>
          <button
            type="button"
            className={`chip ${groupFilter === 'ALL' ? 'active' : ''}`}
            onClick={() => setGroupFilter('ALL')}
          >
            All ({profiles.length})
          </button>
          {groups.map((g) => (
            <button
              key={g}
              type="button"
              className={`chip ${groupFilter === g ? 'active' : ''}`}
              onClick={() => setGroupFilter(g)}
            >
              {g}
            </button>
          ))}
        </div>
      )}

      {loading && profiles.length === 0 ? (
        <SkeletonRegion label="Loading saved SSH hosts" busy className="profile-grid">
          <SkeletonCard lines={3} />
          <SkeletonCard lines={3} />
          <SkeletonCard lines={3} />
        </SkeletonRegion>
      ) : filtered.length === 0 ? (
        <div className="empty-state">
          <Server size={32} />
          <div>
            <strong>{profiles.length === 0 ? 'No SSH hosts saved yet' : 'No hosts match your filters'}</strong>
            <div style={{ marginTop: 4, fontSize: 12.5 }}>
              Add your first server or import an existing <code>~/.ssh/config</code>.
            </div>
          </div>
          {profiles.length === 0 && (
            <button type="button" className="btn btn-primary" onClick={openCreate}>
              <Plus size={15} />
              Add Host
            </button>
          )}
        </div>
      ) : (
        <div className="profile-grid">
          {filtered.map((p) => {
            const profileTabs = tabs.filter((t) => t.profile.id === p.id);
            const liveTab = profileTabs.find((t) => t.connected);
            const reconnectingTab = !liveTab ? profileTabs.find((t) => t.reconnecting) : undefined;
            const disconnectedTab = !liveTab && !reconnectingTab ? profileTabs[0] : undefined;
            return (
            <article key={p.id} className="card">
              <div className="card-header">
                <div style={{ minWidth: 0 }}>
                  <h2 className="card-title">
                    <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {p.name}
                    </span>
                    <EnvBadge tag={p.envTag} customTags={customTags} />
                    {reconnectingTab && (
                      <span className="tab-status-pill reconnecting">
                        {reconnectingTab.reconnectNextInSecs && reconnectingTab.reconnectNextInSecs > 0
                          ? `Reconnecting (${reconnectingTab.reconnectNextInSecs}s)`
                          : 'Reconnecting…'}
                      </span>
                    )}
                    {disconnectedTab && (
                      <span className="tab-status-pill disconnected">Disconnected</span>
                    )}
                  </h2>
                  <div className="card-meta" style={{ marginTop: 3 }}>
                    {p.username}@{p.host}:{p.port}
                  </div>
                </div>
                <div style={{ display: 'flex', gap: 4 }}>
                  <button
                    type="button"
                    className="btn btn-ghost btn-icon"
                    title="Edit host"
                    aria-label={`Edit ${p.name}`}
                    onClick={() => openEdit(p)}
                  >
                    <Pencil size={14} />
                  </button>
                  <button
                    type="button"
                    className="btn btn-ghost btn-icon"
                    title="Delete host"
                    aria-label={`Delete ${p.name}`}
                    onClick={() => {
                      setDeleteTarget(p);
                      setDeleteConfirmName('');
                    }}
                  >
                    <Trash2 size={14} />
                  </button>
                </div>
              </div>

              <div className="chip-row">
                {p.group && <span className="badge badge-neutral">{p.group}</span>}
                <span className="badge badge-accent">
                  <KeyRound size={11} />
                  {p.authMethod === 'password' ? 'Password' : 'Private Key'}
                </span>
                {p.useSudoForOps && <span className="badge badge-neutral">sudo -n</span>}
                {p.jumpHostId && <span className="badge badge-neutral">Jump</span>}
              </div>

              {p.notes && (
                <div style={{ fontSize: 12, color: 'var(--text-secondary)', wordBreak: 'break-word' }}>
                  {p.notes}
                </div>
              )}

              <div className="card-actions">
                <button
                  type="button"
                  className="btn btn-primary btn-sm"
                  onClick={() => runConnect(p, false)}
                >
                  <Plug size={13} />
                  Connect
                </button>
                {onDisconnectProfile && profileTabs.length > 0 && (
                    <button
                      type="button"
                      className="btn btn-danger btn-sm"
                      onClick={() => onDisconnectProfile(p.id)}
                    >
                      <XCircle size={13} />
                      Disconnect
                    </button>
                  )}
                <button
                  type="button"
                  className="btn btn-sm"
                  title="Zero-auth TCP / SSH banner diagnostics"
                  onClick={() => runDiagnostics(p)}
                >
                  <Stethoscope size={13} />
                  Diagnose
                </button>
                {p.macAddress && (
                  <button
                    type="button"
                    className="btn btn-sm"
                    title={`Send Wake-on-LAN to ${p.macAddress}`}
                    onClick={async () => {
                      try {
                        const msg = await transport.sendWol(p.macAddress!);
                        onToast(msg, 'success');
                      } catch (err) {
                        onToast(String(err), 'error');
                      }
                    }}
                  >
                    <Power size={13} />
                    WoL
                  </button>
                )}
                <span style={{ fontSize: 11.5, color: 'var(--text-muted)', marginLeft: 'auto' }}>
                  {p.lastConnected ? `Last: ${new Date(p.lastConnected).toLocaleDateString()}` : 'Never connected'}
                </span>
              </div>
            </article>
            );
          })}
        </div>
      )}

      {/* Create / Edit Profile Modal */}
      <Modal
        open={editorOpen}
        title={draft.id ? `Edit Host — ${draft.name}` : 'New SSH Host'}
        onClose={() => setEditorOpen(false)}
        width="min(620px, calc(100vw - 32px))"
        footer={
          <>
            <button type="button" className="btn" onClick={() => setEditorOpen(false)}>
              Cancel
            </button>
            <button type="submit" form="profile-form" className="btn btn-primary" disabled={saving}>
              {saving ? <Loader2 size={14} /> : null}
              {draft.id ? 'Save Changes' : 'Create Host'}
            </button>
          </>
        }
      >
        <form id="profile-form" onSubmit={handleSave} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div className="field-row">
            <div className="field">
              <label htmlFor="prof-name">Profile Name</label>
              <input
                id="prof-name"
                className="input"
                value={draft.name}
                onChange={(e) => setDraft({ ...draft, name: e.target.value })}
                placeholder="Oracle Prod VM"
                required
                autoFocus
              />
            </div>
            <div className="field">
              <label htmlFor="prof-group">Group</label>
              <input
                id="prof-group"
                className="input"
                value={draft.group}
                onChange={(e) => setDraft({ ...draft, group: e.target.value })}
                placeholder="Cloud / Home Lab"
              />
            </div>
          </div>

          <div className="field-row-3">
            <div className="field">
              <label htmlFor="prof-host">Host / IP</label>
              <input
                id="prof-host"
                className="input mono"
                value={draft.host}
                onChange={(e) => setDraft({ ...draft, host: e.target.value })}
                placeholder="server.example.com"
                spellCheck={false}
                required
              />
            </div>
            <div className="field">
              <label htmlFor="prof-port">Port</label>
              <input
                id="prof-port"
                type="number"
                min={1}
                max={65535}
                className="input mono"
                value={draft.port}
                onChange={(e) => setDraft({ ...draft, port: Number(e.target.value) || 22 })}
                required
              />
            </div>
            <div className="field">
              <label htmlFor="prof-user">Username</label>
              <input
                id="prof-user"
                className="input mono"
                value={draft.username}
                onChange={(e) => setDraft({ ...draft, username: e.target.value })}
                spellCheck={false}
                required
              />
            </div>
          </div>

          <div className="field-row">
            <div className="field">
              <label>Environment Tag</label>
              <EnvTagDropdown
                value={draft.envTag}
                customTags={customTags}
                hostCounts={tagHostCounts}
                onChange={(next) => setDraft({ ...draft, envTag: next })}
                onAddCustomTag={async (name, color) => {
                  if (onAddCustomTag) {
                    await onAddCustomTag(name, color);
                  } else {
                    await transport.addCustomEnvTag(name, color);
                    await onRefresh();
                  }
                }}
                onDeleteCustomTag={async (name) => {
                  if (onDeleteCustomTag) {
                    await onDeleteCustomTag(name);
                  } else {
                    await transport.deleteCustomEnvTag(name);
                    await onRefresh();
                  }
                }}
              />
            </div>
            <div className="field">
              <label htmlFor="prof-jump">Jump Host (Bastion)</label>
              <select
                id="prof-jump"
                className="select"
                value={draft.jumpHostId ?? ''}
                onChange={(e) => setDraft({ ...draft, jumpHostId: e.target.value || null })}
              >
                <option value="">None (direct TCP)</option>
                {profiles
                  .filter((p) => p.id !== draft.id)
                  .map((p) => (
                    <option key={p.id} value={p.id}>
                      {p.name} ({p.host})
                    </option>
                  ))}
              </select>
            </div>
          </div>

          <div className="field">
            <label>Authentication Method</label>
            <div className="segmented">
              <button
                type="button"
                className={draft.authMethod === 'private_key' ? 'active' : ''}
                onClick={() => setDraft({ ...draft, authMethod: 'private_key' as AuthMethod })}
              >
                Private Key
              </button>
              <button
                type="button"
                className={draft.authMethod === 'password' ? 'active' : ''}
                onClick={() => setDraft({ ...draft, authMethod: 'password' as AuthMethod })}
              >
                Password
              </button>
            </div>
          </div>

          {draft.authMethod === 'password' ? (
            <div className="field">
              <label htmlFor="prof-password">SSH Password {draft.id && '(leave blank to keep existing)'}</label>
              <div className="input-with-btn">
                <input
                  id="prof-password"
                  type={showPass ? 'text' : 'password'}
                  className="input mono"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  autoComplete="new-password"
                />
                <button
                  type="button"
                  className="btn btn-icon"
                  aria-label={showPass ? 'Hide password' : 'Show password'}
                  onClick={() => setShowPass((v) => !v)}
                >
                  {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
                </button>
              </div>
            </div>
          ) : (
            <>
              <div className="field">
                <label htmlFor="prof-key-select">Saved Key</label>
                <select
                  id="prof-key-select"
                  className="select"
                  value={draft.keyId ?? ''}
                  onChange={(e) => setDraft({ ...draft, keyId: e.target.value || null })}
                >
                  <option value="">Use local file path below</option>
                  {keys.map((k) => (
                    <option key={k.id} value={k.id}>
                      {k.name} ({k.keyType})
                    </option>
                  ))}
                </select>
              </div>
              {!draft.keyId && (
                <div className="field">
                  <label htmlFor="prof-key-path">Private Key File Path</label>
                  <input
                    id="prof-key-path"
                    className="input mono"
                    value={draft.privateKeyPath}
                    onChange={(e) => setDraft({ ...draft, privateKeyPath: e.target.value })}
                    placeholder="C:\Users\you\.ssh\id_ed25519"
                    spellCheck={false}
                  />
                </div>
              )}
              <div className="field">
                <label htmlFor="prof-passphrase">Key Passphrase (optional)</label>
                <div className="input-with-btn">
                  <input
                    id="prof-passphrase"
                    type={showPassphrase ? 'text' : 'password'}
                    className="input mono"
                    value={passphrase}
                    onChange={(e) => setPassphrase(e.target.value)}
                    autoComplete="new-password"
                  />
                  <button
                    type="button"
                    className="btn btn-icon"
                    aria-label={showPassphrase ? 'Hide passphrase' : 'Show passphrase'}
                    onClick={() => setShowPassphrase((v) => !v)}
                  >
                    {showPassphrase ? <EyeOff size={15} /> : <Eye size={15} />}
                  </button>
                </div>
              </div>
            </>
          )}

          <div className="field-row">
            <div className="field">
              <label htmlFor="prof-mac">Wake-on-LAN MAC (optional)</label>
              <input
                id="prof-mac"
                className="input mono"
                value={draft.macAddress ?? ''}
                onChange={(e) => setDraft({ ...draft, macAddress: e.target.value })}
                placeholder="AA:BB:CC:DD:EE:FF"
                spellCheck={false}
              />
            </div>
            <div className="field" style={{ justifyContent: 'flex-end' }}>
              <label className="checkbox-row">
                <input
                  type="checkbox"
                  checked={draft.useSudoForOps}
                  onChange={(e) => setDraft({ ...draft, useSudoForOps: e.target.checked })}
                />
                Use <code>sudo -n</code> for Docker / Systemd
              </label>
            </div>
          </div>

          <div className="field">
            <label htmlFor="prof-notes">Notes</label>
            <textarea
              id="prof-notes"
              className="textarea"
              value={draft.notes}
              onChange={(e) => setDraft({ ...draft, notes: e.target.value })}
              placeholder="Region, purpose, maintenance notes..."
            />
          </div>

          <details style={{ border: '1px solid var(--border)', borderRadius: 8, padding: '8px 12px', background: 'var(--bg-canvas)' }}>
            <summary style={{ cursor: 'pointer', fontSize: 12.5, fontWeight: 600 }}>
              Remote Desktop Defaults (RDP / VNC)
            </summary>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10, marginTop: 10 }}>
              <div className="field-row">
                <div className="field">
                  <label htmlFor="rd-proto">Protocol</label>
                  <select
                    id="rd-proto"
                    className="select"
                    value={draft.remoteDesktop?.protocol ?? 'auto'}
                    onChange={(e) =>
                      setDraft({
                        ...draft,
                        remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, protocol: e.target.value as RemoteDesktopPrefs['protocol'] },
                      })
                    }
                  >
                    <option value="auto">Auto-Detect Target OS</option>
                    <option value="rdp">Force RDP (:3389)</option>
                    <option value="vnc">Force VNC (:5900)</option>
                  </select>
                </div>
                <div className="field">
                  <label htmlFor="rd-qual">Quality</label>
                  <select
                    id="rd-qual"
                    className="select"
                    value={draft.remoteDesktop?.quality ?? 'balanced'}
                    onChange={(e) =>
                      setDraft({
                        ...draft,
                        remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, quality: e.target.value as RemoteDesktopPrefs['quality'] },
                      })
                    }
                  >
                    <option value="best">Best (LAN / Fiber)</option>
                    <option value="balanced">Balanced</option>
                    <option value="low">Low Bandwidth</option>
                  </select>
                </div>
              </div>
              <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', fontSize: 12.5 }}>
                <label className="checkbox-row">
                  <input
                    type="checkbox"
                    checked={draft.remoteDesktop?.dynamicResize ?? true}
                    onChange={(e) => setDraft({ ...draft, remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, dynamicResize: e.target.checked } })}
                  />
                  Dynamic Resize
                </label>
                <label className="checkbox-row">
                  <input
                    type="checkbox"
                    checked={draft.remoteDesktop?.clipboard ?? true}
                    onChange={(e) => setDraft({ ...draft, remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, clipboard: e.target.checked } })}
                  />
                  Clipboard
                </label>
                <label className="checkbox-row">
                  <input
                    type="checkbox"
                    checked={draft.remoteDesktop?.audio ?? true}
                    onChange={(e) => setDraft({ ...draft, remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, audio: e.target.checked } })}
                  />
                  Audio
                </label>
                <label className="checkbox-row">
                  <input
                    type="checkbox"
                    checked={draft.remoteDesktop?.mic ?? false}
                    onChange={(e) => setDraft({ ...draft, remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, mic: e.target.checked } })}
                  />
                  Mic (Opt-in)
                </label>
                <label className="checkbox-row">
                  <input
                    type="checkbox"
                    checked={draft.remoteDesktop?.multiMon ?? false}
                    onChange={(e) => setDraft({ ...draft, remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, multiMon: e.target.checked } })}
                  />
                  Multi-Monitor
                </label>
                <label className="checkbox-row">
                  <input
                    type="checkbox"
                    checked={draft.remoteDesktop?.viewOnly ?? false}
                    onChange={(e) => setDraft({ ...draft, remoteDesktop: { ...DEFAULT_RD_PREFS, ...draft.remoteDesktop, viewOnly: e.target.checked } })}
                  />
                  View-Only
                </label>
              </div>
            </div>
          </details>
        </form>
      </Modal>

      {/* Delete Confirmation Modal (typed hostname gate for PROD) */}
      <Modal
        open={Boolean(deleteTarget)}
        title="Delete SSH Host"
        onClose={() => setDeleteTarget(null)}
        footer={
          <>
            <button type="button" className="btn" autoFocus onClick={() => setDeleteTarget(null)}>
              Cancel
            </button>
            <button
              type="button"
              className="btn btn-danger"
              disabled={
                Boolean(deleteTarget?.envTag === 'prod' && deleteConfirmName !== deleteTarget.host)
              }
              onClick={handleDelete}
            >
              Delete Profile
            </button>
          </>
        }
      >
        {deleteTarget && (
          <>
            <p style={{ margin: 0 }}>
              Move <strong>{deleteTarget.name}</strong> (<code>{deleteTarget.host}</code>) to the Recycle
              Bin? Deleted hosts stay recoverable for <strong>30 days</strong> in the Recycle Bin and{' '}
              <strong>Days 31–180</strong> in Extended Archive before automatic purge on Day 181.
            </p>
            {deleteTarget.envTag === 'prod' && (
              <>
                <div className="alert alert-danger">
                  <ShieldAlert size={16} style={{ flexShrink: 0 }} />
                  <span>
                    This host is tagged <strong>PROD</strong>. Type <code>{deleteTarget.host}</code> to confirm.
                  </span>
                </div>
                <input
                  className="input mono"
                  value={deleteConfirmName}
                  onChange={(e) => setDeleteConfirmName(e.target.value)}
                  placeholder={deleteTarget.host}
                  aria-label="Confirm production hostname"
                />
              </>
            )}
          </>
        )}
      </Modal>

      {/* 4-Step Handshake & TOFU Host Key Verification Modal */}
      <Modal
        open={Boolean(connectTarget)}
        title={connectTarget ? `Connecting — ${connectTarget.name}` : 'Connecting'}
        onClose={() => {
          setConnectTarget(null);
          setConnectResult(null);
        }}
        footer={
          connectResult?.hostKeyPrompt ? (
            <>
              <button
                type="button"
                className="btn"
                autoFocus
                onClick={() => {
                  setConnectTarget(null);
                  setConnectResult(null);
                }}
              >
                Reject &amp; Abort
              </button>
              <button
                type="button"
                className={connectResult.hostKeyPrompt.isMismatch ? 'btn btn-danger' : 'btn btn-primary'}
                onClick={() => connectTarget && runConnect(connectTarget, true)}
              >
                {connectResult.hostKeyPrompt.isMismatch ? 'Replace Fingerprint & Connect' : 'Trust & Connect'}
              </button>
            </>
          ) : (
            <button
              type="button"
              className="btn"
              onClick={() => {
                setConnectTarget(null);
                setConnectResult(null);
              }}
            >
              Close
            </button>
          )
        }
      >
        {connecting && !connectResult && (
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <Loader2 size={18} className="spin" />
            <span>Running SSH handshake with TOFU verification...</span>
          </div>
        )}
        {connectResult && (
          <>
            {connectResult.steps.length > 0 && (
              <div className="step-list">
                {connectResult.steps.map((s) => (
                  <div key={s.step} className={`step-item ${s.state}`}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      {s.state === 'done' && <CheckCircle2 size={16} color="var(--success)" />}
                      {s.state === 'error' && <XCircle size={16} color="var(--danger)" />}
                      {s.state === 'active' && <Loader2 size={16} />}
                      {s.state === 'pending' && <span style={{ width: 16, display: 'inline-block' }}>·</span>}
                      <span>
                        {s.step}/{s.totalSteps} · {s.label}
                      </span>
                    </div>
                    {s.elapsedMs != null && <span className="mono" style={{ fontSize: 11.5 }}>{s.elapsedMs} ms</span>}
                  </div>
                ))}
              </div>
            )}

            {connectResult.hostKeyPrompt && (
              <div className={`alert ${connectResult.hostKeyPrompt.isMismatch ? 'alert-danger' : 'alert-warning'}`}>
                <AlertTriangle size={18} style={{ flexShrink: 0 }} />
                <div style={{ display: 'flex', flexDirection: 'column', gap: 4, minWidth: 0 }}>
                  <strong>
                    {connectResult.hostKeyPrompt.isMismatch
                      ? 'HOST KEY CHANGED — Possible MITM Attack!'
                      : 'Unknown Host Key (First Connection)'}
                  </strong>
                  <span className="mono" style={{ wordBreak: 'break-all', fontSize: 11.5 }}>
                    {connectResult.hostKeyPrompt.hostKeyId} ({connectResult.hostKeyPrompt.keyType})
                  </span>
                  {connectResult.hostKeyPrompt.expectedFingerprint && (
                    <span className="mono" style={{ wordBreak: 'break-all', fontSize: 11.5 }}>
                      Expected: {connectResult.hostKeyPrompt.expectedFingerprint}
                    </span>
                  )}
                  <span className="mono" style={{ wordBreak: 'break-all', fontSize: 11.5 }}>
                    Presented: {connectResult.hostKeyPrompt.fingerprintSha256}
                  </span>
                </div>
              </div>
            )}

            {connectResult.error && !connectResult.hostKeyPrompt && (
              <div className="alert alert-danger">
                <XCircle size={16} style={{ flexShrink: 0 }} />
                <span>{connectResult.error}</span>
              </div>
            )}

            {connectResult.success && (
              <div className="alert alert-success">
                <CheckCircle2 size={16} style={{ flexShrink: 0 }} />
                <span>
                  PTY session opened!
                  {connectResult.rttMs != null ? ` Latency: ${connectResult.rttMs} ms.` : ''}
                </span>
              </div>
            )}
          </>
        )}
      </Modal>

      {/* Zero-Auth Connection Diagnostics Modal */}
      <Modal
        open={Boolean(diagTarget)}
        title={diagTarget ? `Diagnostics — ${diagTarget.name}` : 'Diagnostics'}
        onClose={() => {
          setDiagTarget(null);
          setDiagResult(null);
        }}
        footer={
          <button type="button" className="btn" onClick={() => setDiagTarget(null)}>
            Close
          </button>
        }
      >
        {diagBusy && (
          <SkeletonRegion label="Probing host diagnostics" busy>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <SkeletonBox width="74%" height={14} />
              <SkeletonBox width="52%" height={13} />
              <span style={{ fontSize: 12.5, color: 'var(--text-secondary)' }}>
                Probing TCP socket &amp; SSH banner (zero auth attempts — Fail2Ban safe)…
              </span>
            </div>
          </SkeletonRegion>
        )}
        {diagResult && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <div className={`alert ${diagResult.tcpReachable ? 'alert-success' : 'alert-danger'}`}>
              {diagResult.tcpReachable ? <CheckCircle2 size={16} /> : <XCircle size={16} />}
              <span>
                {diagResult.host}:{diagResult.port} —{' '}
                {diagResult.tcpReachable
                  ? `Reachable (${diagResult.latencyMs ?? 0} ms)`
                  : diagResult.error || 'Unreachable'}
              </span>
            </div>
            {diagResult.sshBanner && (
              <div className="field">
                <label>SSH Server Banner</label>
                <div className="input mono">{diagResult.sshBanner}</div>
              </div>
            )}
          </div>
        )}
      </Modal>
    </div>
  );
}
