import { useCallback, useEffect, useState } from 'react';
import {
  CheckCircle2,
  Copy,
  FolderOpen,
  Loader2,
  Lock,
  MonitorUp,
  Network,
  Play,
  Plus,
  Power,
  RefreshCw,
  RotateCw,
  Square,
  Trash2,
  Wrench,
  XCircle,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { Modal } from '../components/Modal';
import { SkeletonBox, SkeletonRegion } from '../components/Skeleton';
import { getTransport } from '../platform/transport';
import type {
  CustomEnvTag,
  RemoteDesktopProbe,
  TerminalTabSession,
  TunnelConfig,
  TunnelKind,
  VncBridgeInfo,
} from '../platform/types';

interface TunnelsViewProps {
  session: TerminalTabSession | null;
  customTags?: CustomEnvTag[];
  onExecInTerminal?: (cmd: string) => void;
  onOpenVncTab?: (info: {
    sshSessionId: string;
    profile: TerminalTabSession['profile'];
    tunnelId: string;
    localPort: number;
    remotePort: number;
    bridge: VncBridgeInfo;
  }) => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

type RdStepState = 'pending' | 'active' | 'done' | 'error';
interface RdStep {
  label: string;
  state: RdStepState;
  detail?: string;
}

export function TunnelsView({
  session,
  customTags,
  onExecInTerminal,
  onOpenVncTab,
  onToast,
}: TunnelsViewProps) {
  const transport = getTransport();
  const isDesktop = transport.isDesktop;

  const [savedTunnels, setSavedTunnels] = useState<TunnelConfig[]>([]);
  const [activeMap, setActiveMap] = useState<Record<string, { tunnelId: string; localPort: number }>>({});
  const [newOpen, setNewOpen] = useState(false);
  const [tName, setTName] = useState('Postgres Forward');
  const [tKind, setTKind] = useState<TunnelKind>('local');
  const [tLocalPort, setTLocalPort] = useState(5433);
  const [tRemoteHost, setTRemoteHost] = useState('127.0.0.1');
  const [tRemotePort, setTRemotePort] = useState(5432);

  const [probe, setProbe] = useState<RemoteDesktopProbe | null>(null);
  const [probing, setProbing] = useState(false);
  const [rdRunning, setRdRunning] = useState(false);
  const [rdSteps, setRdSteps] = useState<RdStep[]>([]);
  const [keepXrdp, setKeepXrdp] = useState(Boolean(session?.profile.keepXrdpRunning));
  const [shareFolder, setShareFolder] = useState<string | null>(null);
  const [lastLocalPort, setLastLocalPort] = useState<number | null>(null);

  const [powerAction, setPowerAction] = useState<'reboot' | 'shutdown' | null>(null);
  const [powerConfirm, setPowerConfirm] = useState('');

  const runProbe = useCallback(async () => {
    if (!isDesktop || !session?.connected) return;
    setProbing(true);
    try {
      const res = await transport.rdProbe(session.sessionId);
      setProbe(res);
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setProbing(false);
    }
  }, [isDesktop, session, transport, onToast]);

  useEffect(() => {
    if (!isDesktop) {
      setProbe(null);
      setProbing(false);
      return;
    }
    if (session?.connected) {
      setKeepXrdp(Boolean(session.profile.keepXrdpRunning));
      void runProbe();
    } else {
      setProbe(null);
      setRdSteps([]);
    }
  }, [isDesktop, session?.sessionId, session?.connected, session?.profile.keepXrdpRunning, runProbe]);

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

  const openRemoteDesktopOneClick = async (forceSetup = false) => {
    if (!isDesktop || !session?.connected) return;
    setRdRunning(true);
    const steps: RdStep[] = [
      { label: '1. Inspect target OS & Remote Desktop service', state: 'active' },
      { label: '2. Install / repair packages & anti-crash D-Bus/TLS fix', state: 'pending' },
      { label: '3. Start encrypted SSH loopback tunnel', state: 'pending' },
      { label: '4. Launch Remote Desktop viewer', state: 'pending' },
    ];
    setRdSteps([...steps]);
    try {
      const p = await transport.rdProbe(session.sessionId);
      setProbe(p);
      if (p.protocol === 'unsupported') {
        steps[0] = { ...steps[0], state: 'error', detail: p.message };
        setRdSteps([...steps]);
        onToast(p.message, 'error');
        return;
      }
      steps[0] = {
        ...steps[0],
        state: 'done',
        detail: `${p.distro || p.osFamily} · ${p.protocol.toUpperCase()} :${p.remotePort}`,
      };
      setRdSteps([...steps]);

      if (!p.ready || forceSetup) {
        steps[1] = { ...steps[1], state: 'active', detail: 'Running idempotent setup…' };
        setRdSteps([...steps]);
        const setupOut = await transport.rdRunSetup(session.sessionId, p.osFamily);
        if (p.needsSudoPassword && /sudo: a password is required|permission denied/i.test(setupOut)) {
          steps[1] = { ...steps[1], state: 'error', detail: 'sudo password required — run in interactive Terminal.' };
          setRdSteps([...steps]);
          if (onExecInTerminal) {
            onExecInTerminal(`${setupOut.slice(0, 600)}\n`);
          }
          onToast('Target VM requires a sudo password. Complete setup in Terminal, then click Open Remote Desktop again.', 'error');
          return;
        }
        steps[1] = { ...steps[1], state: 'done', detail: 'Configured & verified' };
      } else {
        steps[1] = { ...steps[1], state: 'done', detail: 'Already installed & ready (skipped install)' };
      }
      setRdSteps([...steps]);

      steps[2] = { ...steps[2], state: 'active' };
      setRdSteps([...steps]);
      const rdPrefs = session.profile.remoteDesktop;
      const wantedProto = rdPrefs?.protocol && rdPrefs.protocol !== 'auto' ? rdPrefs.protocol : p.protocol;
      const targetPort = wantedProto === 'vnc' ? 5900 : 3389;
      const tun = await transport.startLocalTunnel(session.sessionId, '127.0.0.1', 0, '127.0.0.1', targetPort);
      setLastLocalPort(tun.localPort);
      steps[2] = { ...steps[2], state: 'done', detail: `127.0.0.1:${tun.localPort} → :${targetPort}` };
      setRdSteps([...steps]);

      steps[3] = { ...steps[3], state: 'active' };
      setRdSteps([...steps]);
      if (wantedProto === 'vnc') {
        const bridge = await transport.vncStartBridge(tun.localPort);
        steps[3] = { ...steps[3], state: 'done', detail: 'Opened built-in VNC viewer tab' };
        setRdSteps([...steps]);
        onOpenVncTab?.({
          sshSessionId: session.sessionId,
          profile: session.profile,
          tunnelId: tun.tunnelId,
          localPort: tun.localPort,
          remotePort: targetPort,
          bridge,
        });
        onToast(`VNC connected over encrypted loopback :${tun.localPort}.`, 'success');
      } else {
        const launched = await transport.rdLaunchClient(tun.localPort, {
          username: session.profile.username,
          dynamicResize: rdPrefs?.dynamicResize ?? true,
          clipboard: rdPrefs?.clipboard ?? true,
          audio: rdPrefs?.audio ?? true,
          mic: rdPrefs?.mic ?? false,
          drivePath: shareFolder,
          multiMon: rdPrefs?.multiMon ?? false,
          quality: rdPrefs?.quality ?? 'balanced',
        });
        steps[3] = { ...steps[3], state: 'done', detail: launched };
        setRdSteps([...steps]);
        onToast(`${launched} (127.0.0.1:${tun.localPort})`, 'success');
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      const activeIdx = steps.findIndex((s) => s.state === 'active');
      if (activeIdx >= 0) steps[activeIdx] = { ...steps[activeIdx], state: 'error', detail: msg };
      setRdSteps([...steps]);
      onToast(msg, 'error');
    } finally {
      setRdRunning(false);
    }
  };

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title" style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            Tunnels, Remote Desktop &amp; Power
            {session && <EnvBadge tag={session.profile.envTag} customTags={customTags} />}
          </h1>
          <p className="page-subtitle">
            {session?.connected
              ? `Active session: ${session.profile.name} (${session.profile.host})`
              : 'Connect to a host to activate port forwards, 1-Click Remote Desktop, or power controls.'}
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
          {!isDesktop && (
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

        {/* Remote Desktop (Strictly disabled on Web browsers!) */}
        {!isDesktop ? (
          <section
            className="settings-section xrdp-disabled-card"
            aria-disabled="true"
            data-xrdp-disabled="browser"
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <MonitorUp size={16} />
                <h2>Remote Desktop (RDP / VNC)</h2>
                <span className="badge badge-neutral">
                  <Lock size={10} /> Desktop &amp; Android Only
                </span>
              </div>
              <button type="button" className="btn btn-sm" disabled>
                <RefreshCw size={13} /> Check
              </button>
            </div>
            <div className="alert alert-warning">
              <span>
                Remote Desktop is not supported in web browsers. Download the EasySSH app for Windows,
                Linux, or Android to use Remote Desktop.
              </span>
            </div>
            <label className="checkbox-row">
              <input type="checkbox" disabled readOnly checked={false} />
              Keep XRDP service running after disconnect
            </label>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
              <button type="button" className="btn btn-success btn-sm" disabled>
                <Play size={13} /> Start
              </button>
              <button type="button" className="btn btn-danger btn-sm" disabled>
                <Square size={13} /> Stop
              </button>
              <button type="button" className="btn btn-warning btn-sm" disabled>
                <RotateCw size={13} /> Restart
              </button>
              <button type="button" className="btn btn-primary btn-sm" disabled>
                <MonitorUp size={13} /> Open Remote Desktop
              </button>
            </div>
          </section>
        ) : (
          <section className="settings-section">
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <MonitorUp size={16} />
                <h2>1-Click Remote Desktop (RDP &amp; Built-In VNC)</h2>
              </div>
              <button type="button" className="btn btn-sm" disabled={!session?.connected || probing || rdRunning} onClick={() => void runProbe()}>
                <RefreshCw size={13} className={probing ? 'spin' : undefined} /> Inspect Target
              </button>
            </div>

            <SkeletonRegion label="Inspecting target Remote Desktop" busy={probing && !probe}>
              {probing && !probe ? (
                <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                  <SkeletonBox width={110} height={22} radius={999} />
                  <SkeletonBox width={96} height={22} radius={999} />
                  <SkeletonBox width={140} height={22} radius={999} />
                </div>
              ) : probe ? (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                  <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', fontSize: 12.5 }}>
                    <span className="badge badge-neutral">OS: {probe.distro || probe.osFamily}</span>
                    <span className="badge badge-accent">
                      {probe.protocol.toUpperCase()}{probe.remotePort > 0 ? ` :${probe.remotePort}` : ''}
                    </span>
                    <span className={`badge ${probe.ready ? 'badge-dev' : 'badge-staging'}`}>
                      {probe.ready ? 'READY' : 'SETUP NEEDED'}
                    </span>
                    {probe.needsSudoPassword && (
                      <span className="badge badge-staging">sudo password required</span>
                    )}
                  </div>
                  {probe.message && (
                    <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>{probe.message}</div>
                  )}
                </div>
              ) : null}
            </SkeletonRegion>

            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
              <label className="checkbox-row">
                <input type="checkbox" checked={keepXrdp} onChange={(e) => setKeepXrdp(e.target.checked)} />
                Keep XRDP service running after disconnect
              </label>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                <button
                  type="button"
                  className="btn btn-sm"
                  disabled={!session?.connected}
                  onClick={async () => {
                    try {
                      const picked = await transport.pickShareFolder();
                      if (picked) {
                        setShareFolder(picked);
                        onToast(`Shared folder set: ${picked}`, 'success');
                      }
                    } catch (err) {
                      onToast(String(err), 'error');
                    }
                  }}
                >
                  <FolderOpen size={13} /> {shareFolder ? 'Change Share Folder' : 'Share Folder (RDP)'}
                </button>
                {shareFolder && (
                  <span className="mono" style={{ fontSize: 11, color: 'var(--text-secondary)' }}>
                    {shareFolder}
                  </span>
                )}
              </div>
            </div>

            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
              <button
                type="button"
                className="btn btn-primary"
                disabled={!session?.connected || rdRunning}
                onClick={() => void openRemoteDesktopOneClick(false)}
              >
                {rdRunning ? <Loader2 size={14} className="spin" /> : <MonitorUp size={14} />}
                Open Remote Desktop
              </button>
              <button
                type="button"
                className="btn btn-sm"
                disabled={!session?.connected || rdRunning}
                title="Re-run cross-OS package install & D-Bus/TLS anti-crash repair"
                onClick={() => void openRemoteDesktopOneClick(true)}
              >
                <Wrench size={13} /> Re-run Auto-Setup
              </button>
              {lastLocalPort && session && (
                <button
                  type="button"
                  className="btn btn-sm"
                  onClick={() => {
                    const rp = probe?.remotePort || 3389;
                    const cmd = `ssh -N -L 127.0.0.1:${lastLocalPort}:127.0.0.1:${rp} ${session.profile.username}@${session.profile.host} -p ${session.profile.port}`;
                    navigator.clipboard.writeText(cmd).then(() => onToast('Copied SSH tunnel command.', 'success'));
                  }}
                >
                  <Copy size={13} /> Copy Tunnel Cmd
                </button>
              )}
              {probe?.protocol === 'rdp' && (
                <>
                  <button
                    type="button"
                    className="btn btn-success btn-sm"
                    disabled={!session?.connected}
                    onClick={async () => {
                      if (!session) return;
                      try {
                        await transport.opsSystemdAction(session.sessionId, 'xrdp.service', 'start', session.profile.useSudoForOps);
                        onToast('Started xrdp.service', 'success');
                        void runProbe();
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
                        void runProbe();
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
                        void runProbe();
                      } catch (e) { onToast(String(e), 'error'); }
                    }}
                  >
                    <RotateCw size={13} /> Restart
                  </button>
                </>
              )}
            </div>

            {rdSteps.length > 0 && (
              <div className="step-list">
                {rdSteps.map((s) => (
                  <div key={s.label} className={`step-item ${s.state}`}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      {s.state === 'done' && <CheckCircle2 size={15} color="var(--success)" />}
                      {s.state === 'error' && <XCircle size={15} color="var(--danger)" />}
                      {s.state === 'active' && <Loader2 size={15} className="spin" />}
                      {s.state === 'pending' && <span style={{ width: 15, display: 'inline-block' }}>·</span>}
                      <span>{s.label}</span>
                    </div>
                    {s.detail && <span className="mono" style={{ fontSize: 11, color: 'var(--text-secondary)' }}>{s.detail}</span>}
                  </div>
                ))}
              </div>
            )}
          </section>
        )}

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
