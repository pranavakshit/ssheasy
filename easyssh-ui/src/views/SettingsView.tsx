import { FolderOpen, Lock, ShieldCheck, Timer, Trash2 } from 'lucide-react';
import type { LegalDocPath } from '../components/LegalDocModal';
import { getTransport } from '../platform/transport';
import type { AppPreferences, DataDirStatus, KnownHostEntry, ThemeMode } from '../platform/types';
import { getSystemPrefersDark } from '../platform/theme';

const AUTO_DISCONNECT_OPTIONS: Array<{ value: number; label: string }> = [
  { value: 0, label: 'Never (Default)' },
  { value: 5, label: '5 minutes' },
  { value: 10, label: '10 minutes' },
  { value: 15, label: '15 minutes' },
  { value: 30, label: '30 minutes' },
  { value: 60, label: '1 hour' },
  { value: 120, label: '2 hours' },
  { value: 240, label: '4 hours' },
  { value: 480, label: '8 hours' },
];

const APP_LOCK_TIMEOUTS: Array<{ value: number; label: string }> = [
  { value: 0, label: 'Every launch (0s)' },
  { value: 60, label: 'After 1 minute' },
  { value: 300, label: 'After 5 minutes' },
  { value: 900, label: 'After 15 minutes' },
];

interface SettingsViewProps {
  prefs: AppPreferences;
  knownHosts: KnownHostEntry[];
  dataDirStatus: DataDirStatus | null;
  onChangeDataDir: () => Promise<void>;
  onSavePrefs: (next: AppPreferences) => Promise<void>;
  onRemoveKnownHost: (id: string) => Promise<void>;
  onThemeChange: (mode: ThemeMode) => void;
  onOpenLegalDoc?: (path: LegalDocPath) => void;
}

export function SettingsView({
  prefs,
  knownHosts,
  dataDirStatus,
  onChangeDataDir,
  onSavePrefs,
  onRemoveKnownHost,
  onThemeChange,
  onOpenLegalDoc,
}: SettingsViewProps) {
  const sysDark = getSystemPrefersDark();
  const isDesktop = getTransport().isDesktop;
  const legalBase = isDesktop ? (prefs.syncServerUrl || 'https://api.pranavakshit.in/easyssh').replace(/\/+$/, '') : '';

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title">Settings</h1>
          <p className="page-subtitle">Appearance, security locks, session timeouts, known hosts, and legal docs.</p>
        </div>
      </div>

      <div className="settings-stack">
        <section className="settings-section">
          <h2>Appearance</h2>
          <div className="settings-row">
            <div>
              <strong>Color Theme</strong>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Applies across Windows, Linux, Web, and Android. System is currently{' '}
                {sysDark ? 'Dark' : 'Light'}.
              </div>
            </div>
            <div className="segmented" role="group" aria-label="Color theme">
              {(['system', 'light', 'dark'] as ThemeMode[]).map((m) => (
                <button
                  key={m}
                  type="button"
                  className={prefs.themeMode === m ? 'active' : ''}
                  onClick={() => onThemeChange(m)}
                >
                  {m === 'system' ? 'System' : m === 'light' ? 'Light' : 'Dark'}
                </button>
              ))}
            </div>
          </div>
        </section>

        <section className="settings-section">
          <h2>
            <Lock size={15} style={{ verticalAlign: -2, marginRight: 6 }} />
            App Lock &amp; Passkey Confirmation (Opt-In)
          </h2>
          <div className="settings-row">
            <div>
              <strong>Require Biometrics, Passkey, or Password on Launch</strong>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Off by default. Uses Windows Hello / Linux Polkit, WebAuthn Passkeys, or account password fallback. Active SSH &amp; Remote Desktop sessions stay alive behind lock.
              </div>
            </div>
            <label className="checkbox-row" style={{ flexShrink: 0 }}>
              <input
                type="checkbox"
                checked={Boolean(prefs.biometricLockEnabled)}
                onChange={(e) => onSavePrefs({ ...prefs, biometricLockEnabled: e.target.checked })}
              />
              {prefs.biometricLockEnabled ? 'Enabled' : 'Disabled'}
            </label>
          </div>
          {prefs.biometricLockEnabled && (
            <div className="settings-row">
              <div>
                <strong>Re-lock Timeout</strong>
                <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                  How quickly EasySSH locks after losing focus or minimizing.
                </div>
              </div>
              <select
                className="select"
                style={{ width: 190 }}
                value={prefs.appLockTimeoutSecs ?? 0}
                onChange={(e) => onSavePrefs({ ...prefs, appLockTimeoutSecs: Number(e.target.value) })}
              >
                {APP_LOCK_TIMEOUTS.map((o) => (
                  <option key={o.value} value={o.value}>{o.label}</option>
                ))}
              </select>
            </div>
          )}
        </section>

        <section className="settings-section">
          <h2>
            <Timer size={15} style={{ verticalAlign: -2, marginRight: 6 }} />
            Session Timeouts
          </h2>
          <div className="settings-row">
            <div>
              <strong>Auto-Disconnect Idle Remote Sessions</strong>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Disconnects idle SSH, VNC, and RDP sessions after real input stops (60s warning banner, skips auto-reconnect, triggers cloud sync). Background polls do not reset the timer.
              </div>
            </div>
            <select
              className="select"
              style={{ width: 180 }}
              value={prefs.autoDisconnectMins ?? 0}
              onChange={(e) => onSavePrefs({ ...prefs, autoDisconnectMins: Number(e.target.value) })}
            >
              {AUTO_DISCONNECT_OPTIONS.map((o) => (
                <option key={o.value} value={o.value}>{o.label}</option>
              ))}
            </select>
          </div>
          {!isDesktop && (
            <div className="alert alert-warning">
              <span>
                <strong>Web Browser Session Policy:</strong> Web sessions automatically sign out after{' '}
                <strong>5 minutes of inactivity</strong> (with a 60-second warning banner) for security.
              </span>
            </div>
          )}
        </section>

        {dataDirStatus?.dataDir && (
          <section className="settings-section">
            <h2>
              <FolderOpen size={15} style={{ verticalAlign: -2, marginRight: 6 }} />
              Storage Location {dataDirStatus.isPortable && <span className="badge badge-accent" style={{ marginLeft: 6 }}>Portable</span>}
            </h2>
            <div className="settings-row">
              <div style={{ minWidth: 0 }}>
                <div className="mono" style={{ fontSize: 12.5, wordBreak: 'break-all' }}>{dataDirStatus.dataDir}</div>
                <div style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 2 }}>
                  {dataDirStatus.isPortable
                    ? `Remembered permanently in ${dataDirStatus.markerPath || 'easyssh.data-dir.txt'}.`
                    : 'Standard per-user desktop application data folder.'}
                </div>
              </div>
              {dataDirStatus.isPortable && (
                <button type="button" className="btn btn-sm" onClick={onChangeDataDir}>
                  Change Folder…
                </button>
              )}
            </div>
          </section>
        )}

        <section className="settings-section">
          <h2>Defaults &amp; Privacy</h2>
          <div className="settings-row">
            <div>
              <strong>Sync &amp; Relay Server URL</strong>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                HTTPS only. Default: <code>https://api.pranavakshit.in/easyssh</code>. Signed-out desktop/Android apps never contact this server.
              </div>
            </div>
            <input
              className="input mono"
              style={{ width: 290 }}
              value={prefs.syncServerUrl}
              onChange={(e) => onSavePrefs({ ...prefs, syncServerUrl: e.target.value })}
              spellCheck={false}
            />
          </div>
          <div className="settings-row">
            <div>
              <strong>Terminal Scrollback Lines</strong>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>5,000 – 50,000 lines</div>
            </div>
            <select
              className="select"
              style={{ width: 140 }}
              value={prefs.scrollbackLines}
              onChange={(e) => onSavePrefs({ ...prefs, scrollbackLines: Number(e.target.value) })}
            >
              <option value={5000}>5,000</option>
              <option value={10000}>10,000</option>
              <option value={25000}>25,000</option>
              <option value={50000}>50,000</option>
            </select>
          </div>
          <div className="settings-row">
            <div>
              <strong>Clipboard Auto-Clear (Secrets)</strong>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Automatically clears copied passwords, keys, and recovery codes.
              </div>
            </div>
            <select
              className="select"
              style={{ width: 140 }}
              value={prefs.clipboardClearSecs}
              onChange={(e) => onSavePrefs({ ...prefs, clipboardClearSecs: Number(e.target.value) })}
            >
              <option value={15}>15s</option>
              <option value={30}>30s</option>
              <option value={60}>60s</option>
              <option value={0}>Off</option>
            </select>
          </div>
        </section>

        <section className="settings-section">
          <h2>
            <ShieldCheck size={15} style={{ verticalAlign: -2, marginRight: 6 }} />
            Trusted Host Keys (TOFU)
          </h2>
          {knownHosts.length === 0 ? (
            <div style={{ fontSize: 12.5, color: 'var(--text-secondary)' }}>
              No host keys pinned yet. Keys are verified on first connection.
            </div>
          ) : (
            <div className="table-wrapper" tabIndex={0} role="region" aria-label="Known hosts">
              <table>
                <thead>
                  <tr>
                    <th>Host</th>
                    <th>Type</th>
                    <th>SHA-256 Fingerprint</th>
                    <th />
                  </tr>
                </thead>
                <tbody>
                  {knownHosts.map((kh) => (
                    <tr key={kh.hostKeyId}>
                      <td className="mono">{kh.hostKeyId}</td>
                      <td>{kh.keyType}</td>
                      <td className="mono" style={{ fontSize: 11.5 }}>{kh.fingerprintSha256}</td>
                      <td>
                        <button
                          type="button"
                          className="btn btn-ghost btn-icon"
                          aria-label={`Remove ${kh.hostKeyId}`}
                          onClick={() => onRemoveKnownHost(kh.hostKeyId)}
                        >
                          <Trash2 size={14} />
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>

        <section className="settings-section">
          <h2>Legal &amp; Support</h2>
          <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap', fontSize: 12.5, alignItems: 'center' }}>
            {isDesktop && onOpenLegalDoc ? (
              <>
                <button type="button" className="btn btn-ghost btn-sm" style={{ color: 'var(--accent)', padding: '2px 4px', height: 'auto' }} onClick={() => onOpenLegalDoc('/privacy')}>Privacy Policy</button>
                <button type="button" className="btn btn-ghost btn-sm" style={{ color: 'var(--accent)', padding: '2px 4px', height: 'auto' }} onClick={() => onOpenLegalDoc('/eula')}>EULA</button>
                <button type="button" className="btn btn-ghost btn-sm" style={{ color: 'var(--accent)', padding: '2px 4px', height: 'auto' }} onClick={() => onOpenLegalDoc('/tnc')}>Terms &amp; Conditions</button>
                <button type="button" className="btn btn-ghost btn-sm" style={{ color: 'var(--accent)', padding: '2px 4px', height: 'auto' }} onClick={() => onOpenLegalDoc('/account/delete')}>Account Deletion</button>
              </>
            ) : (
              <>
                <a href={`${legalBase}/privacy`} style={{ color: 'var(--accent)' }}>Privacy Policy (/privacy)</a>
                <a href={`${legalBase}/eula`} style={{ color: 'var(--accent)' }}>EULA (/eula)</a>
                <a href={`${legalBase}/tnc`} style={{ color: 'var(--accent)' }}>Terms &amp; Conditions (/tnc)</a>
                <a href={`${legalBase}/account/delete`} style={{ color: 'var(--accent)' }}>Account Deletion (/account/delete)</a>
              </>
            )}
            <a href="mailto:support@pranavakshit.in" style={{ color: 'var(--accent)' }}>support@pranavakshit.in</a>
          </div>
          <div style={{ fontSize: 11.5, color: 'var(--text-muted)' }}>
            EasySSH v{typeof __EASYSSH_VERSION__ === 'string' ? __EASYSSH_VERSION__ : '2.0.0'} · Legal version {prefs.acceptedLegalVersion || 'pending review'}
          </div>
        </section>
      </div>
    </div>
  );
}
