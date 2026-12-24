import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Activity,
  Cpu,
  HardDrive,
  Network,
  RefreshCw,
  ScrollText,
  ShieldCheck,
  Skull,
  Play,
  Square,
  RotateCw,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { Modal } from '../components/Modal';
import type {
  MonitorSnapshot,
  ProcessInfo,
  SecurityPosture,
  SystemdUnit,
  TerminalTabSession,
} from '../platform/types';
import { getTransport } from '../platform/transport';

interface MonitorViewProps {
  session: TerminalTabSession | null;
  defaultIntervalSecs?: number;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

type MonitorTab = 'overview' | 'processes' | 'systemd' | 'security';

function fmtBytes(b: number): string {
  if (b < 1024) return `${b} B`;
  const u = ['KB', 'MB', 'GB', 'TB'];
  let n = b / 1024;
  let i = 0;
  while (n >= 1024 && i < u.length - 1) {
    n /= 1024;
    i++;
  }
  return `${n.toFixed(n < 10 ? 1 : 0)} ${u[i]}`;
}

function Sparkline({ points, color }: { points: number[]; color: string }) {
  const w = 220;
  const h = 44;
  const padded = points.length >= 2 ? points : [0, 0];
  const step = w / Math.max(1, padded.length - 1);
  const coords = padded.map((v, i) => `${(i * step).toFixed(1)},${(h - (Math.max(0, Math.min(100, v)) / 100) * (h - 4) - 2).toFixed(1)}`);
  const dLine = `M ${coords.join(' L ')}`;
  const dArea = `${dLine} L ${w},${h} L 0,${h} Z`;
  return (
    <svg viewBox={`0 0 ${w} ${h}`} className="sparkline" aria-hidden="true">
      <path d={dArea} fill={color} opacity={0.16} />
      <path d={dLine} fill="none" stroke={color} strokeWidth={2} strokeLinejoin="round" />
    </svg>
  );
}

function MeterBar({ percent }: { percent: number }) {
  const clamped = Math.max(0, Math.min(100, percent));
  const color = clamped >= 85 ? 'var(--danger)' : clamped >= 65 ? 'var(--warning)' : 'var(--success)';
  return (
    <div className="meter-track">
      <div className="meter-fill" style={{ width: `${clamped}%`, backgroundColor: color }} />
    </div>
  );
}

export function MonitorView({ session, defaultIntervalSecs = 2, onToast }: MonitorViewProps) {
  const transport = getTransport();
  const [subTab, setSubTab] = useState<MonitorTab>('overview');
  const [intervalSecs, setIntervalSecs] = useState<number>(defaultIntervalSecs);
  const [snap, setSnap] = useState<MonitorSnapshot | null>(null);
  const [cpuHist, setCpuHist] = useState<number[]>([]);
  const [memHist, setMemHist] = useState<number[]>([]);
  const [procs, setProcs] = useState<ProcessInfo[]>([]);
  const [procFilter, setProcFilter] = useState('');
  const [procSort, setProcSort] = useState<'cpu' | 'mem'>('cpu');
  const [units, setUnits] = useState<SystemdUnit[]>([]);
  const [unitFilter, setUnitFilter] = useState('');
  const [unitStateFilter, setUnitStateFilter] = useState<'all' | 'active' | 'inactive' | 'failed'>('all');
  const [posture, setPosture] = useState<SecurityPosture | null>(null);
  const [journalTitle, setJournalTitle] = useState<string | null>(null);
  const [journalText, setJournalText] = useState('');
  const [killTarget, setKillTarget] = useState<{ proc: ProcessInfo; sig: 'SIGTERM' | 'SIGKILL' } | null>(null);
  const [killConfirm, setKillConfirm] = useState('');
  const [loading, setLoading] = useState(false);

  const pollOverview = useCallback(async () => {
    if (!session?.connected) return;
    try {
      const next = await transport.monitorSnapshot(session.sessionId);
      setSnap(next);
      setCpuHist((prev) => [...prev.slice(-59), next.cpu.totalPercent]);
      const memPct = next.memory.totalBytes > 0 ? (next.memory.usedBytes / next.memory.totalBytes) * 100 : 0;
      setMemHist((prev) => [...prev.slice(-59), memPct]);
    } catch (err) {
      onToast(String(err), 'error');
    }
  }, [session, transport, onToast]);

  const loadProcesses = useCallback(async () => {
    if (!session?.connected) return;
    setLoading(true);
    try {
      setProcs(await transport.opsListProcesses(session.sessionId));
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setLoading(false);
    }
  }, [session, transport, onToast]);

  const loadSystemd = useCallback(async () => {
    if (!session?.connected) return;
    setLoading(true);
    try {
      setUnits(await transport.opsListSystemd(session.sessionId));
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setLoading(false);
    }
  }, [session, transport, onToast]);

  const loadPosture = useCallback(async () => {
    if (!session?.connected) return;
    setLoading(true);
    try {
      setPosture(await transport.opsSecurityPosture(session.sessionId));
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setLoading(false);
    }
  }, [session, transport, onToast]);

  useEffect(() => {
    if (!session?.connected) {
      setSnap(null);
      return;
    }
    if (subTab === 'overview') {
      pollOverview();
      if (intervalSecs > 0) {
        const id = window.setInterval(pollOverview, intervalSecs * 1000);
        return () => window.clearInterval(id);
      }
    } else if (subTab === 'processes') {
      loadProcesses();
    } else if (subTab === 'systemd') {
      loadSystemd();
    } else if (subTab === 'security') {
      loadPosture();
    }
  }, [session?.sessionId, session?.connected, subTab, intervalSecs, pollOverview, loadProcesses, loadSystemd, loadPosture]);

  const filteredProcs = useMemo(() => {
    const q = procFilter.trim().toLowerCase();
    return procs
      .filter((p) => !q || p.command.toLowerCase().includes(q) || p.user.toLowerCase().includes(q) || String(p.pid).includes(q))
      .sort((a, b) => (procSort === 'cpu' ? b.cpuPercent - a.cpuPercent : b.memPercent - a.memPercent));
  }, [procs, procFilter, procSort]);

  const filteredUnits = useMemo(() => {
    const q = unitFilter.trim().toLowerCase();
    return units
      .filter((u) => (unitStateFilter === 'all' ? true : u.activeState === unitStateFilter))
      .filter((u) => !q || u.unit.toLowerCase().includes(q) || u.description.toLowerCase().includes(q));
  }, [units, unitFilter, unitStateFilter]);

  if (!session?.connected) {
    return (
      <div className="page-scroll">
        <div className="empty-state" style={{ marginTop: 40 }}>
          <Activity size={32} />
          <strong>Connect to a host to monitor live metrics</strong>
          <span style={{ fontSize: 12.5 }}>Runs on an isolated SSH exec channel without touching your terminal.</span>
        </div>
      </div>
    );
  }

  const memPct = snap && snap.memory.totalBytes > 0 ? (snap.memory.usedBytes / snap.memory.totalBytes) * 100 : 0;

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title" style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            Monitor · {session.profile.name}
            <EnvBadge tag={session.profile.envTag} />
          </h1>
          <p className="page-subtitle">
            {snap ? `${snap.osName} · kernel ${snap.kernel} · ${snap.uptime} · ${snap.users} user(s)` : 'Collecting host metrics...'}
          </p>
        </div>
        <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
          <select
            className="select"
            style={{ width: 'auto' }}
            value={intervalSecs}
            onChange={(e) => setIntervalSecs(Number(e.target.value))}
            aria-label="Poll interval"
          >
            <option value={2}>Poll: 2s</option>
            <option value={5}>Poll: 5s</option>
            <option value={10}>Poll: 10s</option>
            <option value={0}>Paused</option>
          </select>
          <button
            type="button"
            className="btn btn-sm"
            onClick={() => {
              if (subTab === 'overview') pollOverview();
              else if (subTab === 'processes') loadProcesses();
              else if (subTab === 'systemd') loadSystemd();
              else loadPosture();
            }}
          >
            <RefreshCw size={13} className={loading ? 'spin' : undefined} />
            Refresh
          </button>
        </div>
      </div>

      <div className="segmented" style={{ marginBottom: 16 }}>
        {(['overview', 'processes', 'systemd', 'security'] as MonitorTab[]).map((t) => (
          <button key={t} type="button" className={subTab === t ? 'active' : ''} onClick={() => setSubTab(t)}>
            {t === 'overview' ? 'Overview' : t === 'processes' ? 'Processes' : t === 'systemd' ? 'Systemd' : 'Security Posture'}
          </button>
        ))}
      </div>

      {subTab === 'overview' && snap && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <div className="kpi-grid">
            <div className="card">
              <div className="card-header">
                <span className="card-title"><Cpu size={15} /> CPU</span>
                <span className="mono" style={{ fontSize: 18, fontWeight: 700 }}>{snap.cpu.totalPercent.toFixed(1)}%</span>
              </div>
              <Sparkline points={cpuHist} color="var(--accent)" />
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Load: {snap.cpu.load1m.toFixed(2)} / {snap.cpu.load5m.toFixed(2)} / {snap.cpu.load15m.toFixed(2)}
              </div>
              {snap.cpu.perCorePercent.length > 0 && (
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(72px, 1fr))', gap: 6 }}>
                  {snap.cpu.perCorePercent.map((c, idx) => (
                    <div key={idx} style={{ fontSize: 10.5 }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                        <span>C{idx}</span>
                        <span className="mono">{c.toFixed(0)}%</span>
                      </div>
                      <MeterBar percent={c} />
                    </div>
                  ))}
                </div>
              )}
            </div>

            <div className="card">
              <div className="card-header">
                <span className="card-title"><Activity size={15} /> Memory &amp; Swap</span>
                <span className="mono" style={{ fontSize: 18, fontWeight: 700 }}>{memPct.toFixed(1)}%</span>
              </div>
              <Sparkline points={memHist} color="var(--purple)" />
              <div className="mono" style={{ fontSize: 12 }}>
                {fmtBytes(snap.memory.usedBytes)} / {fmtBytes(snap.memory.totalBytes)}
              </div>
              <MeterBar percent={memPct} />
              {snap.memory.swapTotalBytes > 0 && (
                <div style={{ fontSize: 11.5, color: 'var(--text-secondary)' }}>
                  Swap: {fmtBytes(snap.memory.swapUsedBytes)} / {fmtBytes(snap.memory.swapTotalBytes)}
                </div>
              )}
            </div>

            <div className="card">
              <div className="card-header">
                <span className="card-title"><Network size={15} /> Network RX / TX</span>
              </div>
              {snap.net.length === 0 ? (
                <span style={{ fontSize: 12, color: 'var(--text-secondary)' }}>No active non-loopback interfaces</span>
              ) : (
                snap.net.map((iface) => (
                  <div key={iface.name} style={{ fontSize: 12 }}>
                    <strong className="mono">{iface.name}</strong>
                    <div className="mono" style={{ color: 'var(--text-secondary)', fontSize: 11.5 }}>
                      ↓ {fmtBytes(iface.rxBytesPerSec)}/s · ↑ {fmtBytes(iface.txBytesPerSec)}/s
                    </div>
                  </div>
                ))
              )}
            </div>
          </div>

          {snap.gpus.length > 0 && (
            <div className="card">
              <span className="card-title">GPUs (nvidia-smi)</span>
              <div className="kpi-grid">
                {snap.gpus.map((g, idx) => (
                  <div key={idx} className="card" style={{ background: 'var(--bg-canvas)' }}>
                    <strong>{g.name}</strong>
                    <MeterBar percent={g.utilizationPercent} />
                    <div className="mono" style={{ fontSize: 11.5 }}>
                      {g.utilizationPercent.toFixed(0)}% · VRAM {g.vramUsedMb}/{g.vramTotalMb} MB · {g.tempC}°C · {g.powerWatts.toFixed(0)}W
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}

          <div className="card">
            <span className="card-title"><HardDrive size={15} /> Disk Mounts</span>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              {snap.disks.map((d) => (
                <div key={d.mountPoint}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12.5 }}>
                    <span className="mono"><strong>{d.mountPoint}</strong> ({d.filesystem})</span>
                    <span className="mono">{fmtBytes(d.usedBytes)} / {fmtBytes(d.totalBytes)} ({d.percent.toFixed(0)}%)</span>
                  </div>
                  <MeterBar percent={d.percent} />
                </div>
              ))}
            </div>
          </div>

          <div className="card">
            <span className="card-title">Listening Ports ({snap.listeningPorts.length})</span>
            <div className="table-wrapper" tabIndex={0} role="region" aria-label="Listening ports">
              <table>
                <thead>
                  <tr><th>Proto</th><th>Address</th><th>Port</th><th>Process</th></tr>
                </thead>
                <tbody>
                  {snap.listeningPorts.map((p, i) => (
                    <tr key={i}>
                      <td><span className="badge badge-neutral">{p.proto}</span></td>
                      <td className="mono">{p.localAddr}</td>
                      <td className="mono">{p.port}</td>
                      <td className="mono">{p.process || '—'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}

      {subTab === 'processes' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          <div className="toolbar" style={{ marginBottom: 0 }}>
            <input
              className="input"
              style={{ maxWidth: 280 }}
              placeholder="Filter PID, user, command..."
              value={procFilter}
              onChange={(e) => setProcFilter(e.target.value)}
            />
            <div className="segmented">
              <button type="button" className={procSort === 'cpu' ? 'active' : ''} onClick={() => setProcSort('cpu')}>Sort CPU</button>
              <button type="button" className={procSort === 'mem' ? 'active' : ''} onClick={() => setProcSort('mem')}>Sort MEM</button>
            </div>
          </div>
          <div className="table-wrapper" tabIndex={0} role="region" aria-label="Processes">
            <table>
              <thead>
                <tr><th>PID</th><th>User</th><th>CPU%</th><th>MEM%</th><th>Command</th><th>Signal</th></tr>
              </thead>
              <tbody>
                {filteredProcs.map((p) => (
                  <tr key={p.pid}>
                    <td className="mono">{p.pid}</td>
                    <td className="mono">{p.user}</td>
                    <td className="mono">{p.cpuPercent.toFixed(1)}%</td>
                    <td className="mono">{p.memPercent.toFixed(1)}%</td>
                    <td className="mono" style={{ maxWidth: 340, overflow: 'hidden', textOverflow: 'ellipsis' }}>{p.command}</td>
                    <td>
                      <div style={{ display: 'flex', gap: 4 }}>
                        <button type="button" className="btn btn-sm btn-warning" disabled={p.pid <= 1} onClick={() => { setKillTarget({ proc: p, sig: 'SIGTERM' }); setKillConfirm(''); }}>TERM</button>
                        <button type="button" className="btn btn-sm btn-danger" disabled={p.pid <= 1} onClick={() => { setKillTarget({ proc: p, sig: 'SIGKILL' }); setKillConfirm(''); }}>
                          <Skull size={12} /> KILL
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {subTab === 'systemd' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          <div className="toolbar" style={{ marginBottom: 0 }}>
            <input className="input" style={{ maxWidth: 260 }} placeholder="Filter units..." value={unitFilter} onChange={(e) => setUnitFilter(e.target.value)} />
            <div className="segmented">
              {(['all', 'active', 'inactive', 'failed'] as const).map((st) => (
                <button key={st} type="button" className={unitStateFilter === st ? 'active' : ''} onClick={() => setUnitStateFilter(st)}>
                  {st}
                </button>
              ))}
            </div>
          </div>
          <div className="table-wrapper" tabIndex={0} role="region" aria-label="Systemd units">
            <table>
              <thead>
                <tr><th>Unit</th><th>State</th><th>Description</th><th>Actions</th></tr>
              </thead>
              <tbody>
                {filteredUnits.map((u) => (
                  <tr key={u.unit}>
                    <td className="mono">{u.unit}</td>
                    <td>
                      <span className={`badge ${u.activeState === 'active' ? 'badge-dev' : u.activeState === 'failed' ? 'badge-prod' : 'badge-neutral'}`}>
                        {u.activeState}/{u.subState}
                      </span>
                    </td>
                    <td style={{ maxWidth: 280, overflow: 'hidden', textOverflow: 'ellipsis' }}>{u.description}</td>
                    <td>
                      <div style={{ display: 'flex', gap: 4 }}>
                        <button
                          type="button"
                          className="btn btn-sm btn-success"
                          title="Start"
                          onClick={async () => {
                            try {
                              await transport.opsSystemdAction(session.sessionId, u.unit, 'start', session.profile.useSudoForOps);
                              onToast(`Started ${u.unit}`, 'success');
                              loadSystemd();
                            } catch (e) { onToast(String(e), 'error'); }
                          }}
                        >
                          <Play size={12} />
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm btn-danger"
                          title="Stop"
                          onClick={async () => {
                            try {
                              await transport.opsSystemdAction(session.sessionId, u.unit, 'stop', session.profile.useSudoForOps);
                              onToast(`Stopped ${u.unit}`, 'success');
                              loadSystemd();
                            } catch (e) { onToast(String(e), 'error'); }
                          }}
                        >
                          <Square size={12} />
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm btn-warning"
                          title="Restart"
                          onClick={async () => {
                            try {
                              await transport.opsSystemdAction(session.sessionId, u.unit, 'restart', session.profile.useSudoForOps);
                              onToast(`Restarted ${u.unit}`, 'success');
                              loadSystemd();
                            } catch (e) { onToast(String(e), 'error'); }
                          }}
                        >
                          <RotateCw size={12} />
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm"
                          title="journalctl -n 100"
                          onClick={async () => {
                            try {
                              const logs = await transport.opsFetchJournal(session.sessionId, u.unit, 100, session.profile.useSudoForOps);
                              setJournalTitle(u.unit);
                              setJournalText(logs || '(no journal entries)');
                            } catch (e) { onToast(String(e), 'error'); }
                          }}
                        >
                          <ScrollText size={12} />
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {subTab === 'security' && posture && (
        <div className="kpi-grid">
          <div className="card">
            <span className="card-title"><ShieldCheck size={16} /> SSH Daemon Policy</span>
            <div>PermitRootLogin: <strong className="mono">{posture.permitRootLogin}</strong></div>
            <div>PasswordAuthentication: <strong className="mono">{posture.passwordAuthentication}</strong></div>
          </div>
          <div className="card">
            <span className="card-title">Firewall &amp; Intrusion Guard</span>
            <div>UFW: <strong className="mono">{posture.ufwStatus}</strong></div>
            <div>fail2ban: <strong className="mono">{posture.fail2banStatus}</strong></div>
          </div>
          <div className="card">
            <span className="card-title">Patch &amp; Auth Exposure</span>
            <div>Pending security updates: <strong className="mono">{posture.pendingUpdates}</strong></div>
            <div>Recent failed SSH logins: <strong className="mono">{posture.recentFailedLogins}</strong></div>
          </div>
        </div>
      )}

      <Modal
        open={Boolean(journalTitle)}
        title={`journalctl -n 100 · ${journalTitle ?? ''}`}
        onClose={() => setJournalTitle(null)}
        width="min(840px, calc(100vw - 32px))"
        footer={<button type="button" className="btn" onClick={() => setJournalTitle(null)}>Close</button>}
      >
        <pre className="mono" style={{ margin: 0, fontSize: 11.5, maxHeight: 420, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
          {journalText}
        </pre>
      </Modal>

      <Modal
        open={Boolean(killTarget)}
        title={`Send ${killTarget?.sig ?? ''} to PID ${killTarget?.proc.pid ?? ''}?`}
        onClose={() => setKillTarget(null)}
        footer={
          <>
            <button type="button" className="btn" autoFocus onClick={() => setKillTarget(null)}>Cancel</button>
            <button
              type="button"
              className="btn btn-danger"
              disabled={Boolean(session.profile.envTag === 'prod' && killConfirm !== session.profile.host)}
              onClick={async () => {
                if (!killTarget) return;
                try {
                  await transport.opsKillProcess(session.sessionId, killTarget.proc.pid, killTarget.sig, session.profile.useSudoForOps);
                  onToast(`Sent ${killTarget.sig} to PID ${killTarget.proc.pid}.`, 'success');
                  setKillTarget(null);
                  loadProcesses();
                } catch (err) {
                  onToast(String(err), 'error');
                }
              }}
            >
              Send Signal
            </button>
          </>
        }
      >
        {killTarget && (
          <>
            <p style={{ margin: 0 }}>
              Target command: <code>{killTarget.proc.command}</code>
            </p>
            {session.profile.envTag === 'prod' && (
              <>
                <div className="alert alert-danger">
                  PROD host: type <code>{session.profile.host}</code> to confirm.
                </div>
                <input className="input mono" value={killConfirm} onChange={(e) => setKillConfirm(e.target.value)} placeholder={session.profile.host} />
              </>
            )}
          </>
        )}
      </Modal>
    </div>
  );
}
