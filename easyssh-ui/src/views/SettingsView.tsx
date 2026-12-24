import { FolderOpen, ShieldCheck, Trash2 } from 'lucide-react';
import type { AppPreferences, DataDirStatus, KnownHostEntry, ThemeMode } from '../platform/types';
import { getSystemPrefersDark } from '../platform/theme';

interface SettingsViewProps {
  prefs: AppPreferences;
  knownHosts: KnownHostEntry[];
  dataDirStatus: DataDirStatus | null;
  onChangeDataDir: () => Promise<void>;
  onSavePrefs: (next: AppPreferences) => Promise<void>;
  onRemoveKnownHost: (id: string) => Promise<void>;
  onThemeChange: (mode: ThemeMode) => void;
}

export function SettingsView({
  prefs,
  knownHosts,
  dataDirStatus,
  onChangeDataDir,
  onSavePrefs,
  onRemoveKnownHost,
  onThemeChange,
}: SettingsViewProps) {
  const sysDark = getSystemPrefersDark();

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title">Settings</h1>
          <p className="page-subtitle">Appearance, security defaults, known hosts, and legal information.</p>
        </div>
      </div>

      <div className="settings-stack">
        <section className="settings-section">
          <h2>Appearance</h2>
          <div className="settings-row">
            <div>
              <strong>Color Theme</strong>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Applies across Windows, Web, and Android. System is currently{' '}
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
                    : 'Standard per-user Windows AppData folder.'}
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
                HTTPS only. Signed-out Desktop/Android never contact this server.
              </div>
            </div>
            <input
              className="input mono"
              style={{ width: 280 }}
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
          <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap', fontSize: 12.5 }}>
            <a href="/privacy" style={{ color: 'var(--accent)' }}>Privacy Policy (/privacy)</a>
            <a href="/eula" style={{ color: 'var(--accent)' }}>EULA (/eula)</a>
            <a href="/tnc" style={{ color: 'var(--accent)' }}>Terms &amp; Conditions (/tnc)</a>
            <a href="mailto:support@pranavakshit.in" style={{ color: 'var(--accent)' }}>support@pranavakshit.in</a>
          </div>
        </section>
      </div>
    </div>
  );
}
