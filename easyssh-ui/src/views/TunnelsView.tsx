import { useEffect, useState } from 'react';
import {
  Copy,
  Download,
  MonitorUp,
  Network,
  Plus,
  Power,
  RefreshCw,
  RotateCw,
  Square,
  Play,
  Trash2,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { Modal } from '../components/Modal';
import type { TerminalTabSession, TunnelConfig, TunnelKind } from '../platform/types';
import { getTransport } from '../platform/transport';

interface TunnelsViewProps {
  session: TerminalTabSession | null;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

const INSTALL_XRDP_CMD = 'sudo apt-get update && sudo apt-get install -y xrdp xfce4 xfce4-goodies && sudo systemctl enable --now xrdp';

export function TunnelsView({ session, onToast }: TunnelsViewProps) {
  const transport = getTransport();
  const [savedTunnels, setSavedTunnels] = useState<TunnelConfig[]>([]);
  const [activeMap, setActiveMap] = useState<Record<string, { tunnelId: string; localPort: number }>>({});
  const [newOpen, setNewOpen] = useState(false);
  const [tName, setTName] = useState('Postgres Forward');
  const [tKind, setTKind] = useState<TunnelKind>('local');
  const [tLocalPort, setTLocalPort] = useState(5433);
  const [tRemoteHost, setTRemoteHost] = useState('127.0.0.1');
  const [tRemotePort, setTRemotePort] = useState(5432);

  const [xrdpInfo, setXrdpInfo] = useState<{ installed: string; active: string; desktop: string } | null>(null);
  const [keepXrdp, setKeepXrdp] = useState(false);
  const [installPreviewOpen, setInstallPreviewOpen] = useState(false);

  const [powerAction, setPowerAction] = useState<'reboot' | 'shutdown' | null>(null);
  const [powerConfirm, setPowerConfirm] = useState('');

  const refreshXrdp = async () => {
    if (!session?.connected) return;
    try {
      const raw = await transport.opsXrdpStatus(session.sessionId);
      const kv: Record<string, string> = {};
      raw.split('\n').forEach((line) => {
        const i = line.indexOf('=');
        if (i > 0) kv[line.slice(0, i).trim()] = line.slice(i + 1).trim();
      });
      setXrdpInfo({
        installed: kv.INSTALLED || 'no',
        active: kv.ACTIVE || 'inactive',
        desktop: kv.DESKTOP || '(none)',
      });
    } catch (err) {
      onToast(String(err), 'error');
    }
  };

  useEffect(() => {
    if (session?.connected) {
      refreshXrdp();
    } else {
      setXrdpInfo(null);
    }
  }, [session?.sessionId, session?.connected]);

  const cliCommand = (t: TunnelConfig) => {
    const target = session ? `${session.profile.username}@${session.profile.host} -p ${session.profile.port}` : 'user@host';
    if (t.kind === 'dynamic_socks5') return `ssh -N -D 127.0.0.1:${t.localPort} ${target}`;
    if (t.kind === 'remote') return `ssh -N -R ${t.remotePort}:${t.remoteHost}:${t.localPort} ${target}`;
    return `ssh -N -L 127.0.0.1:${t.localPort}:${t.remoteHost}:${t.remotePort} ${target}`;
  };

  const toggleTunnel = async (t: TunnelConfig) => {
    if (!session?.connected) return;
    const running = activeMap[t.id];
    if (running) {
      await transport.stopLocalTunnel(running.tunnelId);
      setActiveMap((prev) => {
        const copy = { ...prev };
        delete copy[t.id];
        return copy;
      });
      onToast(`Stopped tunnel "${t.name}".`, 'info');
    } else if (t.kind === 'local') {
      try {
        const info = await transport.startLocalTunnel(session.sessionId, '127.0.0.1', t.localPort, t.remoteHost, t.remotePort);
        setActiveMap((prev) => ({ ...prev, [t.id]: { tunnelId: info.tunnelId, localPort: info.localPort } }));
        onToast(`Tunnel active on 127.0.0.1:${info.localPort}.`, 'success');
      } catch (err) {
        onToast(String(err), 'error');
      }
    } else {
      navigator.clipboard.writeText(cliCommand(t)).catch(() => {});
      onToast('Copied OpenSSH command for Remote/SOCKS5 tunnel.', 'info');
    }
  };

  const downloadRdpFile = (port: number) => {
    const rdp = [
      `full address:s:127.0.0.1:${port}`,
      `username:s:${session?.profile.username ?? 'ubuntu'}`,
      'screen mode id:i:2',
      'desktopwidth:i:1440',
      'desktopheight:i:900',
      'redirectclipboard:i:1',
    ].join('\r\n');
    const blob = new Blob([rdp], { type: 'application/x-rdp' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${session?.profile.name || 'easyssh'}.rdp`;
    a.click();
    URL.revokeObjectURL(url);
    onToast(`Downloaded .rdp profile targeting 127.0.0.1:${port}.`, 'success');
  };

  const launchDesktopRdp = async () => {
    if (!session?.connected) return;
    try {
      const tun = await transport.startLocalTunnel(session.sessionId, '127.0.0.1', 0, '127.0.0.1', 3389);
      await transport.launchMstsc(tun.localPort);
      onToast(`Launched mstsc.exe on ephemeral loopback port ${tun.localPort}.`, 'success');
    } catch (err) {
      onToast(String(err), 'error');
    }
  };

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title" style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            Tunnels, XRDP &amp; Power
            {session && <EnvBadge tag={session.profile.envTag} />}
          </h1>
          <p className="page-subtitle">
            {session?.connected
              ? `Active session: ${session.profile.name} (${session.profile.host})`
              : 'Connect to a host to activate port forwards, XRDP, or power controls.'}
          </p>
        </div>
        <button type="button" className="btn btn-primary btn-sm" onClick={() => setNewOpen(true)}>
          <Plus size={14} /> New Tunnel
        </button>
      </div>

      <div className="settings-stack" style={{ maxWidth: 960 }}>
        {/* Tunnels */}
        <section className="settings-section">
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Network size={16} />
            <h2>Port Forwarding Tunnels</h2>
          </div>
          {!transport.isDesktop && (
            <div className="alert alert-warning">
              <span>Browsers cannot bind local TCP sockets. Saved tunnels show copyable OpenSSH CLI commands.</span>
            </div>
          )}
          {savedTunnels.length === 0 ? (
            <div style={{ fontSize: 12.5, color: 'var(--text-secondary)' }}>No tunnels configured yet.</div>
          ) : (
            savedTunnels.map((t) => {
              const running = activeMap[t.id];
              return (
                <div key={t.id} className="settings-row">
                  <div>
                    <strong>{t.name}</strong>{' '}
                    <span className="badge badge-neutral">{t.kind}</span>{' '}
                    {running && <span className="badge badge-dev">LIVE :{running.localPort}</span>}
                    <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 2 }}>
                      {cliCommand(t)}
                    </div>
                  </div>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <button type="button" className="btn btn-sm" title="Copy ssh CLI" onClick={() => navigator.clipboard.writeText(cliCommand(t)).then(() => onToast('Copied CLI command.', 'success'))}>
                      <Copy size={13} />
                    </button>
                    <button
                      type="button"
                      className={`btn btn-sm ${running ? 'btn-danger' : 'btn-success'}`}
                      disabled={!session?.connected}
                      onClick={() => toggleTunnel(t)}
                    >
                      {running ? 'Stop' : 'Start'}
                    </button>
                    <button type="button" className="btn btn-ghost btn-icon" onClick={() => setSavedTunnels((prev) => prev.filter((x) => x.id !== t.id))}>
                      <Trash2 size={14} />
                    </button>
                  </div>
                </div>
              );
            })
          )}
        </section>

        {/* XRDP */}
        <section className="settings-section">
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <MonitorUp size={16} />
              <h2>XRDP Remote Desktop</h2>
            </div>
            <button type="button" className="btn btn-sm" disabled={!session?.connected} onClick={refreshXrdp}>
              <RefreshCw size={13} /> Check
            </button>
          </div>
          {xrdpInfo && (
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', fontSize: 12.5 }}>
              <span className={`badge ${xrdpInfo.installed === 'yes' ? 'badge-dev' : 'badge-staging'}`}>
                Installed: {xrdpInfo.installed}
              </span>
              <span className={`badge ${xrdpInfo.active === 'active' ? 'badge-dev' : 'badge-neutral'}`}>
                Service: {xrdpInfo.active}
              </span>
              <span className="badge badge-neutral">Sessions: {xrdpInfo.desktop}</span>
            </div>
          )}
          <label className="checkbox-row">
            <input type="checkbox" checked={keepXrdp} onChange={(e) => setKeepXrdp(e.target.checked)} />
            Keep XRDP service running after disconnect
          </label>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            {xrdpInfo?.installed !== 'yes' && (
              <button type="button" className="btn btn-warning btn-sm" disabled={!session?.connected} onClick={() => setInstallPreviewOpen(true)}>
                Preview &amp; Install XRDP
              </button>
            )}
            <button
              type="button"
              className="btn btn-success btn-sm"
              disabled={!session?.connected}
              onClick={async () => {
                if (!session) return;
                try {
                  await transport.opsSystemdAction(session.sessionId, 'xrdp.service', 'start', session.profile.useSudoForOps);
                  onToast('Started xrdp.service', 'success');
                  refreshXrdp();
                } catch (e) { onToast(String(e), 'error'); }
              }}
            >
              <Play size={13} /> Start
            </button>
            <button
              type="button"
              className="btn btn-danger btn-sm"
              disabled={!session?.connected}
              onClick={async () => {
                if (!session) return;
                try {
                  await transport.opsSystemdAction(session.sessionId, 'xrdp.service', 'stop', session.profile.useSudoForOps);
                  onToast('Stopped xrdp.service', 'success');
                  refreshXrdp();
                } catch (e) { onToast(String(e), 'error'); }
              }}
            >
              <Square size={13} /> Stop
            </button>
            <button
              type="button"
              className="btn btn-warning btn-sm"
              disabled={!session?.connected}
              onClick={async () => {
                if (!session) return;
                try {
                  await transport.opsSystemdAction(session.sessionId, 'xrdp.service', 'restart', session.profile.useSudoForOps);
                  onToast('Restarted xrdp.service', 'success');
                  refreshXrdp();
                } catch (e) { onToast(String(e), 'error'); }
              }}
            >
              <RotateCw size={13} /> Restart
            </button>
            <button type="button" className="btn btn-sm" disabled={!session?.connected} onClick={() => downloadRdpFile(33890)}>
              <Download size={13} /> Download .rdp
            </button>
            {transport.isDesktop && (
              <button type="button" className="btn btn-primary btn-sm" disabled={!session?.connected} onClick={launchDesktopRdp}>
                <MonitorUp size={13} /> Launch mstsc.exe
              </button>
            )}
          </div>
        </section>

        {/* Power Actions */}
        <section className="settings-section">
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Power size={16} />
            <h2>Host Power Actions</h2>
          </div>
          <div style={{ display: 'flex', gap: 8 }}>
            <button type="button" className="btn btn-warning" disabled={!session?.connected} onClick={() => { setPowerAction('reboot'); setPowerConfirm(''); }}>
              Reboot Host
            </button>
            <button type="button" className="btn btn-danger" disabled={!session?.connected} onClick={() => { setPowerAction('shutdown'); setPowerConfirm(''); }}>
              Shutdown Host
            </button>
          </div>
        </section>
      </div>

      {/* Add Tunnel Modal */}
      <Modal
        open={newOpen}
        title="New Port Forward Tunnel"
        onClose={() => setNewOpen(false)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setNewOpen(false)}>Cancel</button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={() => {
                setSavedTunnels((prev) => [
                  ...prev,
                  {
                    id: crypto.randomUUID(),
                    profileId: session?.profile.id ?? '',
                    name: tName.trim() || 'Tunnel',
                    kind: tKind,
                    bindHost: '127.0.0.1',
                    localPort: tLocalPort,
                    remoteHost: tRemoteHost,
                    remotePort: tRemotePort,
                    autoStart: false,
                  },
                ]);
                setNewOpen(false);
              }}
            >
              Save Tunnel
            </button>
          </>
        }
      >
        <div className="field"><label htmlFor="tun-name">Name</label><input id="tun-name" className="input" value={tName} onChange={(e) => setTName(e.target.value)} autoFocus /></div>
        <div className="field">
          <label htmlFor="tun-kind">Type</label>
          <select id="tun-kind" className="select" value={tKind} onChange={(e) => setTKind(e.target.value as TunnelKind)}>
            <option value="local">Local (-L)</option>
            <option value="remote">Remote (-R)</option>
            <option value="dynamic_socks5">Dynamic SOCKS5 (-D)</option>
          </select>
        </div>
        <div className="field-row-3">
          <div className="field"><label htmlFor="tun-lp">Local Port</label><input id="tun-lp" type="number" className="input mono" value={tLocalPort} onChange={(e) => setTLocalPort(Number(e.target.value))} /></div>
          <div className="field"><label htmlFor="tun-rh">Remote Host</label><input id="tun-rh" className="input mono" value={tRemoteHost} onChange={(e) => setTRemoteHost(e.target.value)} /></div>
          <div className="field"><label htmlFor="tun-rp">Remote Port</label><input id="tun-rp" type="number" className="input mono" value={tRemotePort} onChange={(e) => setTRemotePort(Number(e.target.value))} /></div>
        </div>
      </Modal>

      {/* Explicit XRDP Install Command Preview Modal (NO silent apt-get!) */}
      <Modal
        open={installPreviewOpen}
        title="Confirm XRDP Installation Command"
        onClose={() => setInstallPreviewOpen(false)}
        footer={
          <>
            <button type="button" className="btn" autoFocus onClick={() => setInstallPreviewOpen(false)}>Cancel</button>
            <button
              type="button"
              className="btn btn-warning"
              onClick={async () => {
                if (!session) return;
                try {
                  await transport.opsExecRaw(session.sessionId, INSTALL_XRDP_CMD);
                  onToast('XRDP installation command finished.', 'success');
                  setInstallPreviewOpen(false);
                  refreshXrdp();
                } catch (e) { onToast(String(e), 'error'); }
              }}
            >
              Run Reviewed Command
            </button>
          </>
        }
      >
        <p style={{ margin: 0, fontSize: 12.5 }}>
          EasySSH never installs system packages silently. Review the exact command before running on{' '}
          <strong>{session?.profile.host}</strong>:
        </p>
        <pre className="mono" style={{ margin: 0, padding: 10, borderRadius: 6, background: 'var(--bg-canvas)', border: '1px solid var(--border)', whiteSpace: 'pre-wrap' }}>
          {INSTALL_XRDP_CMD}
        </pre>
      </Modal>

      {/* Power Action Modal with PROD hostname gate */}
      <Modal
        open={Boolean(powerAction)}
        title={`Confirm ${powerAction === 'reboot' ? 'Reboot' : 'Shutdown'}`}
        onClose={() => setPowerAction(null)}
        footer={
          <>
            <button type="button" className="btn" autoFocus onClick={() => setPowerAction(null)}>Cancel</button>
            <button
              type="button"
              className="btn btn-danger"
              disabled={Boolean(session?.profile.envTag === 'prod' && powerConfirm !== session.profile.host)}
              onClick={async () => {
                if (!session || !powerAction) return;
                try {
                  await transport.opsPowerAction(session.sessionId, powerAction, session.profile.useSudoForOps);
                  onToast(`Sent ${powerAction} command to ${session.profile.name}.`, 'info');
                  setPowerAction(null);
                } catch (e) { onToast(String(e), 'error'); }
              }}
            >
              Confirm {powerAction === 'reboot' ? 'Reboot' : 'Shutdown'}
            </button>
          </>
        }
      >
        <p style={{ margin: 0 }}>
          Are you sure you want to <strong>{powerAction}</strong> <code>{session?.profile.host}</code>?
        </p>
        {session?.profile.envTag === 'prod' && (
          <>
            <div className="alert alert-danger">PROD host: type <code>{session.profile.host}</code> to confirm.</div>
            <input className="input mono" value={powerConfirm} onChange={(e) => setPowerConfirm(e.target.value)} placeholder={session.profile.host} />
          </>
        )}
      </Modal>
    </div>
  );
}
