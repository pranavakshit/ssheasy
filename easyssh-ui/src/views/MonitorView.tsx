import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Activity,
  Cpu,
  HardDrive,
  Maximize2,
  Network,
  Play,
  RefreshCw,
  RotateCw,
  ScrollText,
  ShieldCheck,
  Skull,
  Square,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { Modal } from '../components/Modal';
import { SkeletonBox, SkeletonCard, SkeletonRegion, SkeletonRows } from '../components/Skeleton';
import type {
  DiskMount,
  ListeningPort,
  MonitorSnapshot,
  NetInterfaceStat,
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

type MonitorTab = 'overview' | 'processes' | 'security';

type DetailOverlay =
  | null
  | { kind: 'system' }
  | { kind: 'uptime' }
  | { kind: 'users' }
  | { kind: 'gpu' }
  | { kind: 'cpu' }
  | { kind: 'memory' }
  | { kind: 'disks'; selected?: DiskMount }
  | { kind: 'network'; selectedIface?: string; selectedPort?: ListeningPort }
  | { kind: 'process'; proc: ProcessInfo }
  | { kind: 'unit'; unit: SystemdUnit }
  | { kind: 'security' };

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

function Sparkline({
  points,
  color,
  large = false,
}: {
  points: number[];
  color: string;
  large?: boolean;
}) {
  const w = 320;
  const h = large ? 58 : 44;
  const padded = points.length >= 2 ? points : [0, 0];
  const step = w / Math.max(1, padded.length - 1);
  const coords = padded.map(
    (v, i) =>
      `${(i * step).toFixed(1)},${(h - (Math.max(0, Math.min(100, v)) / 100) * (h - 6) - 3).toFixed(1)}`,
  );
  const dLine = `M ${coords.join(' L ')}`;
  const dArea = `${dLine} L ${w},${h} L 0,${h} Z`;
  return (
    <svg
      viewBox={`0 0 ${w} ${h}`}
      preserveAspectRatio="none"
      className={large ? 'mon-sparkline-lg' : 'sparkline'}
      aria-hidden="true"
    >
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

function cardClickProps(onOpen: () => void) {
  return {
    role: 'button' as const,
    tabIndex: 0,
    onClick: onOpen,
    onKeyDown: (e: React.KeyboardEvent) => {
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        onOpen();
      }
    },
  };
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
  const [selectedUnit, setSelectedUnit] = useState<string | null>(null);
  const [journalText, setJournalText] = useState('');
  const [journalLoading, setJournalLoading] = useState(false);
  const [posture, setPosture] = useState<SecurityPosture | null>(null);

  const [detail, setDetail] = useState<DetailOverlay>(null);
  const [netSearch, setNetSearch] = useState('');
  const [portSearch, setPortSearch] = useState('');
  const [killTarget, setKillTarget] = useState<{ proc: ProcessInfo; sig: 'SIGTERM' | 'SIGKILL' } | null>(null);
  const [killConfirm, setKillConfirm] = useState('');

  const [loadingOverview, setLoadingOverview] = useState(false);
  const [loadingProcs, setLoadingProcs] = useState(false);
  const [loadingUnits, setLoadingUnits] = useState(false);
  const [loadingSecurity, setLoadingSecurity] = useState(false);

  const pollOverview = useCallback(async (isInitial = false) => {
    if (!session?.connected) return;
    if (isInitial) setLoadingOverview(true);
    try {
      const next = await transport.monitorSnapshot(session.sessionId);
      setSnap(next);
      setCpuHist((prev) => [...prev.slice(-59), next.cpu.totalPercent]);
      const memPct = next.memory.totalBytes > 0 ? (next.memory.usedBytes / next.memory.totalBytes) * 100 : 0;
      setMemHist((prev) => [...prev.slice(-59), memPct]);
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      if (isInitial) setLoadingOverview(false);
    }
  }, [session, transport, onToast]);

  const loadJournal = useCallback(
    async (unitName: string) => {
      if (!session?.connected) return;
      setSelectedUnit(unitName);
      setJournalLoading(true);
      try {
        const logs = await transport.opsFetchJournal(session.sessionId, unitName, 100, session.profile.useSudoForOps);
        setJournalText(logs || '(no journal entries)');
      } catch (err) {
        setJournalText(`Failed loading journal: ${String(err)}`);
      } finally {
        setJournalLoading(false);
      }
    },
    [session, transport],
  );

  const loadProcessesAndUnits = useCallback(async () => {
    if (!session?.connected) return;
    setLoadingProcs(true);
    setLoadingUnits(true);
    try {
      const [pRes, uRes] = await Promise.all([
        transport.opsListProcesses(session.sessionId),
        transport.opsListSystemd(session.sessionId),
      ]);
      setProcs(pRes);
      setUnits(uRes);
      const preferred =
        selectedUnit && uRes.some((u) => u.unit === selectedUnit)
          ? selectedUnit
          : uRes.find((u) => u.activeState === 'failed')?.unit ?? uRes[0]?.unit;
      if (preferred) {
        void loadJournal(preferred);
      }
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setLoadingProcs(false);
      setLoadingUnits(false);
    }
  }, [session, transport, onToast, selectedUnit, loadJournal]);

  const loadPosture = useCallback(async () => {
    if (!session?.connected) return;
    setLoadingSecurity(true);
    try {
      setPosture(await transport.opsSecurityPosture(session.sessionId));
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setLoadingSecurity(false);
    }
  }, [session, transport, onToast]);

  useEffect(() => {
    if (!session?.connected) {
      setSnap(null);
      return;
    }
    if (subTab === 'overview') {
      void pollOverview(snap === null);
      if (intervalSecs > 0) {
        const id = window.setInterval(() => void pollOverview(false), intervalSecs * 1000);
        return () => window.clearInterval(id);
      }
    } else if (subTab === 'processes') {
      void loadProcessesAndUnits();
    } else if (subTab === 'security') {
      void loadPosture();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session?.sessionId, session?.connected, subTab, intervalSecs]);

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

  const sortedNet = useMemo<NetInterfaceStat[]>(() => {
    if (!snap) return [];
    return [...snap.net].sort(
      (a, b) => b.rxBytesPerSec + b.txBytesPerSec - (a.rxBytesPerSec + a.txBytesPerSec) || b.rxBytes + b.txBytes - (a.rxBytes + a.txBytes),
    );
  }, [snap]);

  const totalRxRate = useMemo(() => sortedNet.reduce((sum, n) => sum + n.rxBytesPerSec, 0), [sortedNet]);
  const totalTxRate = useMemo(() => sortedNet.reduce((sum, n) => sum + n.txBytesPerSec, 0), [sortedNet]);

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
  const memFreeBytes = snap ? Math.max(0, snap.memory.availableBytes) : 0;
  const activeGpu = snap?.gpus[0] ?? null;

  return (
    <div className="page-scroll">
      <div className="page-header" style={{ marginBottom: 12 }}>
        <div>
          <h1 className="page-title" style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            Monitor · {session.profile.name}
            <EnvBadge tag={session.profile.envTag} />
          </h1>
          <p className="page-subtitle">
            {snap
              ? `${snap.osName} · ${snap.kernel}${snap.arch ? ` · ${snap.arch}` : ''} · Click any card or row to expand`
              : 'Collecting live host metrics…'}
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
            <option value={2}>2s Live</option>
            <option value={5}>5s Live</option>
            <option value={10}>10s Live</option>
            <option value={0}>Paused</option>
          </select>
          <button
            type="button"
            className="btn btn-sm"
            onClick={() => {
              if (subTab === 'overview') void pollOverview(false);
              else if (subTab === 'processes') void loadProcessesAndUnits();
              else void loadPosture();
            }}
          >
            <RefreshCw size={13} className={loadingOverview || loadingProcs || loadingSecurity ? 'spin' : undefined} />
            Refresh
          </button>
        </div>
      </div>

      <div className="segmented" style={{ marginBottom: 14 }}>
        <button type="button" className={subTab === 'overview' ? 'active' : ''} onClick={() => setSubTab('overview')}>
          Overview
        </button>
        <button type="button" className={subTab === 'processes' ? 'active' : ''} onClick={() => setSubTab('processes')}>
          Processes &amp; Systemd
        </button>
        <button type="button" className={subTab === 'security' ? 'active' : ''} onClick={() => setSubTab('security')}>
          Security Posture
        </button>
      </div>

      {/* ─── Win / 07: Exact 3-Row Overview Layout ─────────────────────────── */}
      {subTab === 'overview' && (
        <SkeletonRegion label="Loading live server metrics" busy={!snap}>
          {!snap ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div className="mon-kpi-strip">
                <SkeletonCard lines={2} height={88} />
                <SkeletonCard lines={2} height={88} />
                <SkeletonCard lines={2} height={88} />
                <SkeletonCard lines={2} height={88} />
              </div>
              <div className="mon-two-col">
                <SkeletonCard lines={4} height={178} />
                <SkeletonCard lines={4} height={178} />
              </div>
              <div className="mon-two-col">
                <SkeletonCard lines={5} height={240} />
                <SkeletonCard lines={5} height={240} />
              </div>
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              {/* Row 1: 4-Card KPI Strip */}
              <div className="mon-kpi-strip">
                <div className="mon-kpi-card clickable-card" {...cardClickProps(() => setDetail({ kind: 'system' }))}>
                  <span className="mon-kpi-label">System</span>
                  <span className="mon-kpi-value accent">{snap.osName || 'Linux'}</span>
                  <span className="mon-kpi-sub mono">
                    {snap.kernel}
                    {snap.arch ? ` · ${snap.arch.toUpperCase()}` : ''}
                  </span>
                </div>
                <div className="mon-kpi-card clickable-card" {...cardClickProps(() => setDetail({ kind: 'uptime' }))}>
                  <span className="mon-kpi-label">Uptime</span>
                  <span className="mon-kpi-value success">{snap.uptime.replace(/^up\s+/i, '') || '—'}</span>
                  <span className="mon-kpi-sub mono">
                    Load {snap.cpu.load1m.toFixed(2)} / {snap.cpu.load5m.toFixed(2)} / {snap.cpu.load15m.toFixed(2)}
                  </span>
                </div>
                <div className="mon-kpi-card clickable-card" {...cardClickProps(() => setDetail({ kind: 'users' }))}>
                  <span className="mon-kpi-label">Logged Users</span>
                  <span className="mon-kpi-value">{snap.users} session{snap.users === 1 ? '' : 's'}</span>
                  <span className="mon-kpi-sub mono">{snap.loggedUsersDetail || 'Active SSH/TTY users'}</span>
                </div>
                <div className="mon-kpi-card clickable-card" {...cardClickProps(() => setDetail({ kind: 'gpu' }))}>
                  <span className="mon-kpi-label">GPU (Auto)</span>
                  <span className="mon-kpi-value">
                    {activeGpu ? `${activeGpu.utilizationPercent.toFixed(0)}% · ${activeGpu.tempC}°C` : 'Not Detected'}
                  </span>
                  <span className="mon-kpi-sub mono">
                    {activeGpu ? `${activeGpu.name} (${activeGpu.vramUsedMb}/${activeGpu.vramTotalMb} MB)` : 'Checks nvidia-smi'}
                  </span>
                </div>
              </div>

              {/* Row 2: Equal-Height Sparkline Cards */}
              <div className="mon-two-col">
                <div
                  className="card mon-spark-card clickable-card"
                  {...cardClickProps(() => setDetail({ kind: 'cpu' }))}
                >
                  <div className="card-header" style={{ alignItems: 'center' }}>
                    <span className="card-title">
                      <Cpu size={15} /> CPU Utilization ({snap.cpu.perCorePercent.length || 1} vCPU)
                    </span>
                    <span className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--accent)' }}>
                      {snap.cpu.totalPercent.toFixed(1)}%
                    </span>
                  </div>
                  <Sparkline points={cpuHist} color="var(--accent)" large />
                  <div
                    style={{
                      display: 'grid',
                      gridTemplateColumns: `repeat(${Math.min(4, Math.max(1, snap.cpu.perCorePercent.length))}, minmax(0, 1fr))`,
                      gap: 8,
                    }}
                  >
                    {snap.cpu.perCorePercent.slice(0, 8).map((c, idx) => (
                      <div key={idx} style={{ fontSize: 10.5 }}>
                        <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                          <span className="mono" style={{ color: 'var(--text-muted)' }}>C{idx}</span>
                          <span className="mono">{c.toFixed(0)}%</span>
                        </div>
                        <MeterBar percent={c} />
                      </div>
                    ))}
                  </div>
                </div>

                <div
                  className="card mon-spark-card clickable-card"
                  {...cardClickProps(() => setDetail({ kind: 'memory' }))}
                >
                  <div className="card-header" style={{ alignItems: 'center' }}>
                    <span className="card-title">
                      <Activity size={15} /> Memory &amp; Swap ({fmtBytes(snap.memory.totalBytes)})
                    </span>
                    <span className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--success)' }}>
                      {fmtBytes(snap.memory.usedBytes)} / {memPct.toFixed(0)}%
                    </span>
                  </div>
                  <Sparkline points={memHist} color="var(--success)" large />
                  <div className="mon-mem-breakdown mono">
                    <div>
                      <span>Used</span>
                      <strong style={{ color: 'var(--success)' }}>{fmtBytes(snap.memory.usedBytes)}</strong>
                    </div>
                    <div>
                      <span>Cached</span>
                      <strong style={{ color: 'var(--accent)' }}>{fmtBytes(snap.memory.cachedBytes)}</strong>
                    </div>
                    <div>
                      <span>Free</span>
                      <strong>{fmtBytes(memFreeBytes)}</strong>
                    </div>
                    <div>
                      <span>Swap</span>
                      <strong>
                        {fmtBytes(snap.memory.swapUsedBytes)} / {fmtBytes(snap.memory.swapTotalBytes)}
                      </strong>
                    </div>
                  </div>
                </div>
              </div>

              {/* Row 3: Bounded Scrollable Disks + Network & Listening Ports */}
              <div className="mon-two-col">
                <div className="card mon-scroll-card">
                  <div className="card-header" style={{ alignItems: 'center' }}>
                    <span
                      className="card-title clickable-card"
                      {...cardClickProps(() => setDetail({ kind: 'disks' }))}
                    >
                      <HardDrive size={15} /> Disk &amp; Storage Mounts (df -P)
                    </span>
                    <button
                      type="button"
                      className="btn btn-ghost btn-icon"
                      title="Expand disks"
                      onClick={() => setDetail({ kind: 'disks' })}
                    >
                      <Maximize2 size={13} />
                    </button>
                  </div>
                  <div className="mon-scroll-body">
                    {snap.disks.length === 0 ? (
                      <span style={{ fontSize: 12, color: 'var(--text-secondary)' }}>No mounts reported</span>
                    ) : (
                      snap.disks.map((d) => (
                        <div
                          key={d.mountPoint}
                          className="clickable-card"
                          style={{ padding: '6px 8px', borderRadius: 6, border: '1px solid transparent' }}
                          {...cardClickProps(() => setDetail({ kind: 'disks', selected: d }))}
                        >
                          <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12, gap: 8 }}>
                            <span className="mono" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                              <strong>{d.mountPoint}</strong>{' '}
                              <span style={{ color: 'var(--text-muted)' }}>({d.filesystem})</span>
                            </span>
                            <span className="mono" style={{ whiteSpace: 'nowrap', color: 'var(--text-secondary)' }}>
                              {fmtBytes(d.usedBytes)} / {fmtBytes(d.totalBytes)} ({d.percent.toFixed(0)}%)
                            </span>
                          </div>
                          <MeterBar percent={d.percent} />
                        </div>
                      ))
                    )}
                  </div>
                </div>

                <div className="card mon-scroll-card">
                  <div className="card-header" style={{ alignItems: 'center', flexWrap: 'wrap' }}>
                    <span
                      className="card-title clickable-card"
                      {...cardClickProps(() => setDetail({ kind: 'network' }))}
                    >
                      <Network size={15} /> Network &amp; Listening Ports (ss -tulpn)
                    </span>
                    <span className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)' }}>
                      ↓ {fmtBytes(totalRxRate)}/s · ↑ {fmtBytes(totalTxRate)}/s
                    </span>
                  </div>

                  {sortedNet.length > 0 && (
                    <div className="mon-net-strip">
                      {sortedNet.slice(0, 6).map((iface) => {
                        const active = iface.rxBytesPerSec + iface.txBytesPerSec > 0;
                        return (
                          <button
                            key={iface.name}
                            type="button"
                            className={`mon-net-chip mono ${active ? 'active' : ''}`}
                            onClick={() => setDetail({ kind: 'network', selectedIface: iface.name })}
                          >
                            <strong>{iface.name}</strong>
                            <span>↓{fmtBytes(iface.rxBytesPerSec)}/s</span>
                            <span>↑{fmtBytes(iface.txBytesPerSec)}/s</span>
                          </button>
                        );
                      })}
                      {sortedNet.length > 6 && (
                        <button
                          type="button"
                          className="mon-net-chip"
                          onClick={() => setDetail({ kind: 'network' })}
                        >
                          +{sortedNet.length - 6} more
                        </button>
                      )}
                    </div>
                  )}

                  <div className="mon-scroll-body">
                    {snap.listeningPorts.length === 0 ? (
                      <span style={{ fontSize: 12, color: 'var(--text-secondary)' }}>No listening ports detected</span>
                    ) : (
                      snap.listeningPorts.map((p, i) => (
                        <div
                          key={`${p.proto}-${p.localAddr}-${p.port}-${i}`}
                          className="mon-port-row clickable-card"
                          {...cardClickProps(() => setDetail({ kind: 'network', selectedPort: p }))}
                        >
                          <span className="badge badge-accent" style={{ justifyContent: 'center' }}>{p.proto}</span>
                          <span className="mono" style={{ fontWeight: 600 }}>:{p.port}</span>
                          <span className="mono" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {p.process || '—'}
                          </span>
                          <span className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                            {p.localAddr}
                          </span>
                        </div>
                      ))
                    )}
                  </div>
                </div>
              </div>
            </div>
          )}
        </SkeletonRegion>
      )}

      {/* ─── Win / 08: Split Processes & Systemd + Inline journalctl ─────────── */}
      {subTab === 'processes' && (
        <div className="ops-split-grid">
          <div className="card" style={{ padding: 12 }}>
            <div className="card-header" style={{ alignItems: 'center', flexWrap: 'wrap' }}>
              <span className="card-title">Processes ({filteredProcs.length} total)</span>
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}>
                <input
                  className="input"
                  style={{ width: 170, padding: '4px 8px', fontSize: 12 }}
                  placeholder="Filter pid/name…"
                  value={procFilter}
                  onChange={(e) => setProcFilter(e.target.value)}
                />
                <div className="segmented">
                  <button type="button" className={procSort === 'cpu' ? 'active' : ''} onClick={() => setProcSort('cpu')}>CPU</button>
                  <button type="button" className={procSort === 'mem' ? 'active' : ''} onClick={() => setProcSort('mem')}>MEM</button>
                </div>
              </div>
            </div>
            <SkeletonRegion label="Loading running processes" busy={loadingProcs && procs.length === 0}>
              <div className="table-wrapper ops-proc-table-wrap" tabIndex={0} role="region" aria-label="Processes">
                <table>
                  <thead>
                    <tr><th>PID</th><th>User</th><th>CPU%</th><th>MEM%</th><th>Command</th><th>Signal</th></tr>
                  </thead>
                  <tbody>
                    {loadingProcs && procs.length === 0 ? (
                      <SkeletonRows count={8} columns={6} />
                    ) : (
                      filteredProcs.map((p) => (
                        <tr
                          key={p.pid}
                          className="clickable-row"
                          onClick={() => setDetail({ kind: 'process', proc: p })}
                        >
                          <td className="mono">{p.pid}</td>
                          <td className="mono">{p.user}</td>
                          <td className="mono" style={{ color: p.cpuPercent >= 10 ? 'var(--warning)' : undefined }}>
                            {p.cpuPercent.toFixed(1)}%
                          </td>
                          <td className="mono">{p.memPercent.toFixed(1)}%</td>
                          <td className="mono" style={{ maxWidth: 220, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {p.command}
                          </td>
                          <td onClick={(e) => e.stopPropagation()}>
                            <div style={{ display: 'flex', gap: 4 }}>
                              <button
                                type="button"
                                className="btn btn-sm btn-warning"
                                style={{ padding: '2px 6px', fontSize: 10.5 }}
                                disabled={p.pid <= 1}
                                onClick={() => { setKillTarget({ proc: p, sig: 'SIGTERM' }); setKillConfirm(''); }}
                              >
                                TERM
                              </button>
                              <button
                                type="button"
                                className="btn btn-sm btn-danger"
                                style={{ padding: '2px 6px', fontSize: 10.5 }}
                                disabled={p.pid <= 1}
                                onClick={() => { setKillTarget({ proc: p, sig: 'SIGKILL' }); setKillConfirm(''); }}
                              >
                                KILL
                              </button>
                            </div>
                          </td>
                        </tr>
                      ))
                    )}
                  </tbody>
                </table>
              </div>
            </SkeletonRegion>
          </div>

          <div className="ops-systemd-col">
            <div className="card" style={{ padding: 12 }}>
              <div className="card-header" style={{ alignItems: 'center', flexWrap: 'wrap' }}>
                <span className="card-title">Systemd Services ({filteredUnits.length})</span>
                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                  <input
                    className="input"
                    style={{ width: 130, padding: '4px 8px', fontSize: 12 }}
                    placeholder="Filter unit…"
                    value={unitFilter}
                    onChange={(e) => setUnitFilter(e.target.value)}
                  />
                  <div className="segmented">
                    {(['all', 'active', 'failed'] as const).map((st) => (
                      <button
                        key={st}
                        type="button"
                        style={{ padding: '3px 8px', fontSize: 11 }}
                        className={unitStateFilter === st ? 'active' : ''}
                        onClick={() => setUnitStateFilter(st)}
                      >
                        {st}
                      </button>
                    ))}
                  </div>
                </div>
              </div>
              <SkeletonRegion label="Loading systemd services" busy={loadingUnits && units.length === 0}>
                <div className="ops-systemd-list">
                  {loadingUnits && units.length === 0 ? (
                    Array.from({ length: 6 }).map((_, i) => (
                      <div key={i} className="ops-unit-row" style={{ cursor: 'default' }}>
                        <SkeletonBox width="52%" height={13} />
                        <SkeletonBox width={64} height={20} radius={999} />
                      </div>
                    ))
                  ) : (
                    filteredUnits.map((u) => (
                      <div
                        key={u.unit}
                        className={`ops-unit-row ${selectedUnit === u.unit ? 'selected' : ''}`}
                        {...cardClickProps(() => {
                          void loadJournal(u.unit);
                          setDetail({ kind: 'unit', unit: u });
                        })}
                      >
                        <div style={{ minWidth: 0, flex: 1 }}>
                          <div className="mono" style={{ fontSize: 12, fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {u.unit}
                          </div>
                        </div>
                        <span
                          className={`badge ${
                            u.activeState === 'active'
                              ? 'badge-dev'
                              : u.activeState === 'failed'
                                ? 'badge-prod'
                                : 'badge-neutral'
                          }`}
                        >
                          {u.activeState}
                        </span>
                        <div style={{ display: 'flex', gap: 3 }} onClick={(e) => e.stopPropagation()}>
                          <button
                            type="button"
                            className="btn btn-sm btn-ghost btn-icon"
                            title="Restart"
                            onClick={async () => {
                              try {
                                await transport.opsSystemdAction(session.sessionId, u.unit, 'restart', session.profile.useSudoForOps);
                                onToast(`Restarted ${u.unit}`, 'success');
                                void loadProcessesAndUnits();
                              } catch (e) { onToast(String(e), 'error'); }
                            }}
                          >
                            <RotateCw size={12} />
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm btn-ghost btn-icon"
                            title="View journalctl"
                            onClick={() => void loadJournal(u.unit)}
                          >
                            <ScrollText size={12} />
                          </button>
                        </div>
                      </div>
                    ))
                  )}
                </div>
              </SkeletonRegion>
            </div>

            <div className="ops-journal-pane">
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <span className="mono" style={{ fontSize: 11.5, fontWeight: 700 }}>
                  journalctl -u {selectedUnit || 'select-service'} -n 100
                </span>
                {selectedUnit && (
                  <button
                    type="button"
                    className="btn btn-ghost btn-icon"
                    title="Expand unit details"
                    onClick={() => {
                      const u = units.find((x) => x.unit === selectedUnit);
                      if (u) setDetail({ kind: 'unit', unit: u });
                    }}
                  >
                    <Maximize2 size={12} />
                  </button>
                )}
              </div>
              <SkeletonRegion label="Loading systemd journal" busy={journalLoading}>
                {journalLoading ? (
                  <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                    <SkeletonBox width="92%" height={11} />
                    <SkeletonBox width="78%" height={11} />
                    <SkeletonBox width="86%" height={11} />
                    <SkeletonBox width="64%" height={11} />
                  </div>
                ) : (
                  <pre className="mono ops-journal-pre">
                    {journalText || 'Click a systemd service above to inspect its recent journal logs.'}
                  </pre>
                )}
              </SkeletonRegion>
            </div>
          </div>
        </div>
      )}

      {/* ─── Security Posture ───────────────────────────────────────────────── */}
      {subTab === 'security' && (
        <SkeletonRegion label="Loading security posture" busy={loadingSecurity && !posture}>
          {loadingSecurity && !posture ? (
            <div className="kpi-grid">
              <SkeletonCard lines={2} />
              <SkeletonCard lines={2} />
              <SkeletonCard lines={2} />
            </div>
          ) : posture ? (
            <div className="kpi-grid">
              <div className="card clickable-card" {...cardClickProps(() => setDetail({ kind: 'security' }))}>
                <span className="card-title"><ShieldCheck size={16} /> SSH Daemon Policy</span>
                <div>PermitRootLogin: <strong className="mono">{posture.permitRootLogin}</strong></div>
                <div>PasswordAuthentication: <strong className="mono">{posture.passwordAuthentication}</strong></div>
              </div>
              <div className="card clickable-card" {...cardClickProps(() => setDetail({ kind: 'security' }))}>
                <span className="card-title">Firewall &amp; Intrusion Guard</span>
                <div>UFW: <strong className="mono">{posture.ufwStatus}</strong></div>
                <div>fail2ban: <strong className="mono">{posture.fail2banStatus}</strong></div>
              </div>
              <div className="card clickable-card" {...cardClickProps(() => setDetail({ kind: 'security' }))}>
                <span className="card-title">Patch &amp; Auth Exposure</span>
                <div>Pending security updates: <strong className="mono">{posture.pendingUpdates}</strong></div>
                <div>Recent failed SSH logins: <strong className="mono">{posture.recentFailedLogins}</strong></div>
              </div>
            </div>
          ) : null}
        </SkeletonRegion>
      )}

      {/* ─── Centered Click-to-Expand Detail Overlays ──────────────────────── */}
      <Modal
        open={detail !== null}
        title={
          detail?.kind === 'system'
            ? 'System Details'
            : detail?.kind === 'uptime'
              ? 'Uptime & Load Averages'
              : detail?.kind === 'users'
                ? 'Logged-In Sessions'
                : detail?.kind === 'gpu'
                  ? 'GPU Telemetry (nvidia-smi)'
                  : detail?.kind === 'cpu'
                    ? 'CPU Utilization & Per-Core Load'
                    : detail?.kind === 'memory'
                      ? 'Memory & Swap Breakdown'
                      : detail?.kind === 'disks'
                        ? 'Disk & Storage Mounts'
                        : detail?.kind === 'network'
                          ? 'Network Interfaces & Listening Ports'
                          : detail?.kind === 'process'
                            ? `Process PID ${detail.proc.pid}`
                            : detail?.kind === 'unit'
                              ? detail.unit.unit
                              : detail?.kind === 'security'
                                ? 'Security Posture Summary'
                                : ''
        }
        onClose={() => setDetail(null)}
        width="min(860px, calc(100vw - 32px))"
        footer={<button type="button" className="btn btn-primary" onClick={() => setDetail(null)}>Close</button>}
      >
        {detail?.kind === 'system' && snap && (
          <div style={{ display: 'grid', gap: 8, fontSize: 13 }}>
            <div>OS: <strong className="mono">{snap.osName}</strong></div>
            <div>Kernel: <strong className="mono">{snap.kernel}</strong></div>
            <div>Architecture: <strong className="mono">{snap.arch || 'unknown'}</strong></div>
            <div>Host: <strong className="mono">{session.profile.username}@{session.profile.host}:{session.profile.port}</strong></div>
          </div>
        )}
        {detail?.kind === 'uptime' && snap && (
          <div style={{ display: 'grid', gap: 8, fontSize: 13 }}>
            <div>Uptime: <strong className="mono">{snap.uptime}</strong></div>
            <div>Load Average (1m / 5m / 15m): <strong className="mono">{snap.cpu.load1m.toFixed(2)} / {snap.cpu.load5m.toFixed(2)} / {snap.cpu.load15m.toFixed(2)}</strong></div>
          </div>
        )}
        {detail?.kind === 'users' && snap && (
          <div style={{ display: 'grid', gap: 8, fontSize: 13 }}>
            <div>Active Sessions: <strong>{snap.users}</strong></div>
            <div className="mono" style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
              {snap.loggedUsersDetail || 'No interactive user TTY details returned.'}
            </div>
          </div>
        )}
        {detail?.kind === 'gpu' && snap && (
          snap.gpus.length === 0 ? (
            <div style={{ fontSize: 13, color: 'var(--text-secondary)' }}>No NVIDIA GPU reported via <code>nvidia-smi</code> on this host.</div>
          ) : (
            <div className="kpi-grid">
              {snap.gpus.map((g, idx) => (
                <div key={idx} className="card" style={{ background: 'var(--bg-canvas)' }}>
                  <strong>{g.name}</strong>
                  <MeterBar percent={g.utilizationPercent} />
                  <div className="mono" style={{ fontSize: 12 }}>
                    Util {g.utilizationPercent.toFixed(0)}% · VRAM {g.vramUsedMb}/{g.vramTotalMb} MB · {g.tempC}°C · {g.powerWatts.toFixed(1)}W
                  </div>
                </div>
              ))}
            </div>
          )
        )}
        {detail?.kind === 'cpu' && snap && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <Sparkline points={cpuHist} color="var(--accent)" large />
            <div className="mono" style={{ fontSize: 13 }}>
              Total: <strong>{snap.cpu.totalPercent.toFixed(1)}%</strong> · Load {snap.cpu.load1m.toFixed(2)} / {snap.cpu.load5m.toFixed(2)} / {snap.cpu.load15m.toFixed(2)}
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(110px, 1fr))', gap: 8 }}>
              {snap.cpu.perCorePercent.map((c, idx) => (
                <div key={idx} className="card" style={{ padding: 8, background: 'var(--bg-canvas)' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12 }}>
                    <span className="mono">Core {idx}</span>
                    <strong className="mono">{c.toFixed(1)}%</strong>
                  </div>
                  <MeterBar percent={c} />
                </div>
              ))}
            </div>
          </div>
        )}
        {detail?.kind === 'memory' && snap && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <Sparkline points={memHist} color="var(--success)" large />
            <MeterBar percent={memPct} />
            <div className="mon-mem-breakdown mono" style={{ fontSize: 12.5 }}>
              <div><span>Total</span><strong>{fmtBytes(snap.memory.totalBytes)}</strong></div>
              <div><span>Used</span><strong style={{ color: 'var(--success)' }}>{fmtBytes(snap.memory.usedBytes)}</strong></div>
              <div><span>Cached</span><strong style={{ color: 'var(--accent)' }}>{fmtBytes(snap.memory.cachedBytes)}</strong></div>
              <div><span>Buffers</span><strong>{fmtBytes(snap.memory.buffersBytes)}</strong></div>
              <div><span>Available</span><strong>{fmtBytes(snap.memory.availableBytes)}</strong></div>
              <div><span>Swap Used</span><strong>{fmtBytes(snap.memory.swapUsedBytes)} / {fmtBytes(snap.memory.swapTotalBytes)}</strong></div>
            </div>
          </div>
        )}
        {detail?.kind === 'disks' && snap && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10, maxHeight: 440, overflowY: 'auto' }}>
            {snap.disks.map((d) => (
              <div
                key={d.mountPoint}
                className="card"
                style={{
                  padding: 10,
                  background: detail.selected?.mountPoint === d.mountPoint ? 'var(--accent-soft)' : 'var(--bg-canvas)',
                }}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12.5 }}>
                  <strong className="mono">{d.mountPoint} ({d.filesystem})</strong>
                  <span className="mono">{d.percent.toFixed(1)}%</span>
                </div>
                <MeterBar percent={d.percent} />
                <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)' }}>
                  Used {fmtBytes(d.usedBytes)} · Free {fmtBytes(d.availBytes)} · Total {fmtBytes(d.totalBytes)}
                </div>
              </div>
            ))}
          </div>
        )}
        {detail?.kind === 'network' && snap && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                <strong>Network Interfaces ({sortedNet.length})</strong>
                <input
                  className="input"
                  style={{ width: 200, padding: '4px 8px', fontSize: 12 }}
                  placeholder="Filter interface…"
                  value={netSearch}
                  onChange={(e) => setNetSearch(e.target.value)}
                />
              </div>
              <div className="table-wrapper" style={{ maxHeight: 190, overflowY: 'auto' }}>
                <table>
                  <thead>
                    <tr><th>Interface</th><th>RX Rate</th><th>TX Rate</th><th>Total RX</th><th>Total TX</th></tr>
                  </thead>
                  <tbody>
                    {sortedNet
                      .filter((n) => !netSearch.trim() || n.name.toLowerCase().includes(netSearch.trim().toLowerCase()))
                      .map((n) => (
                        <tr
                          key={n.name}
                          style={detail.selectedIface === n.name ? { background: 'var(--accent-soft)' } : undefined}
                        >
                          <td className="mono"><strong>{n.name}</strong></td>
                          <td className="mono">{fmtBytes(n.rxBytesPerSec)}/s</td>
                          <td className="mono">{fmtBytes(n.txBytesPerSec)}/s</td>
                          <td className="mono">{fmtBytes(n.rxBytes)}</td>
                          <td className="mono">{fmtBytes(n.txBytes)}</td>
                        </tr>
                      ))}
                  </tbody>
                </table>
              </div>
            </div>

            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                <strong>Listening Ports ({snap.listeningPorts.length})</strong>
                <input
                  className="input"
                  style={{ width: 200, padding: '4px 8px', fontSize: 12 }}
                  placeholder="Filter port/process…"
                  value={portSearch}
                  onChange={(e) => setPortSearch(e.target.value)}
                />
              </div>
              <div className="table-wrapper" style={{ maxHeight: 220, overflowY: 'auto' }}>
                <table>
                  <thead>
                    <tr><th>Proto</th><th>Port</th><th>Bind Address</th><th>Process</th></tr>
                  </thead>
                  <tbody>
                    {snap.listeningPorts
                      .filter((p) => {
                        const q = portSearch.trim().toLowerCase();
                        return !q || String(p.port).includes(q) || p.process.toLowerCase().includes(q) || p.localAddr.toLowerCase().includes(q);
                      })
                      .map((p, i) => (
                        <tr
                          key={i}
                          style={
                            detail.selectedPort &&
                            detail.selectedPort.port === p.port &&
                            detail.selectedPort.proto === p.proto
                              ? { background: 'var(--accent-soft)' }
                              : undefined
                          }
                        >
                          <td><span className="badge badge-accent">{p.proto}</span></td>
                          <td className="mono">:{p.port}</td>
                          <td className="mono">{p.localAddr}</td>
                          <td className="mono">{p.process || '—'}</td>
                        </tr>
                      ))}
                  </tbody>
                </table>
              </div>
            </div>
          </div>
        )}
        {detail?.kind === 'process' && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div className="mon-mem-breakdown mono" style={{ fontSize: 12.5 }}>
              <div><span>PID</span><strong>{detail.proc.pid}</strong></div>
              <div><span>User</span><strong>{detail.proc.user}</strong></div>
              <div><span>CPU%</span><strong>{detail.proc.cpuPercent.toFixed(1)}%</strong></div>
              <div><span>MEM%</span><strong>{detail.proc.memPercent.toFixed(1)}%</strong></div>
            </div>
            <pre className="mono" style={{ margin: 0, padding: 10, borderRadius: 6, background: 'var(--bg-canvas)', border: '1px solid var(--border)', whiteSpace: 'pre-wrap', wordBreak: 'break-all' }}>
              {detail.proc.command}
            </pre>
            <div style={{ display: 'flex', gap: 8 }}>
              <button
                type="button"
                className="btn btn-warning btn-sm"
                disabled={detail.proc.pid <= 1}
                onClick={() => { setKillTarget({ proc: detail.proc, sig: 'SIGTERM' }); setKillConfirm(''); setDetail(null); }}
              >
                Send SIGTERM
              </button>
              <button
                type="button"
                className="btn btn-danger btn-sm"
                disabled={detail.proc.pid <= 1}
                onClick={() => { setKillTarget({ proc: detail.proc, sig: 'SIGKILL' }); setKillConfirm(''); setDetail(null); }}
              >
                <Skull size={13} /> Send SIGKILL
              </button>
            </div>
          </div>
        )}
        {detail?.kind === 'unit' && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
              <span className={`badge ${detail.unit.activeState === 'active' ? 'badge-dev' : detail.unit.activeState === 'failed' ? 'badge-prod' : 'badge-neutral'}`}>
                {detail.unit.activeState}/{detail.unit.subState}
              </span>
              <span style={{ fontSize: 12.5, color: 'var(--text-secondary)' }}>{detail.unit.description}</span>
            </div>
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
              <button
                type="button"
                className="btn btn-success btn-sm"
                onClick={async () => {
                  try {
                    await transport.opsSystemdAction(session.sessionId, detail.unit.unit, 'start', session.profile.useSudoForOps);
                    onToast(`Started ${detail.unit.unit}`, 'success');
                    void loadProcessesAndUnits();
                  } catch (e) { onToast(String(e), 'error'); }
                }}
              >
                <Play size={13} /> Start
              </button>
              <button
                type="button"
                className="btn btn-danger btn-sm"
                onClick={async () => {
                  try {
                    await transport.opsSystemdAction(session.sessionId, detail.unit.unit, 'stop', session.profile.useSudoForOps);
                    onToast(`Stopped ${detail.unit.unit}`, 'success');
                    void loadProcessesAndUnits();
                  } catch (e) { onToast(String(e), 'error'); }
                }}
              >
                <Square size={13} /> Stop
              </button>
              <button
                type="button"
                className="btn btn-warning btn-sm"
                onClick={async () => {
                  try {
                    await transport.opsSystemdAction(session.sessionId, detail.unit.unit, 'restart', session.profile.useSudoForOps);
                    onToast(`Restarted ${detail.unit.unit}`, 'success');
                    void loadProcessesAndUnits();
                  } catch (e) { onToast(String(e), 'error'); }
                }}
              >
                <RotateCw size={13} /> Restart
              </button>
            </div>
            <pre className="mono" style={{ margin: 0, padding: 10, borderRadius: 6, background: 'var(--bg-canvas)', border: '1px solid var(--border)', fontSize: 11.5, maxHeight: 320, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
              {journalLoading ? 'Loading journalctl…' : journalText || '(no journal entries)'}
            </pre>
          </div>
        )}
        {detail?.kind === 'security' && posture && (
          <div style={{ display: 'grid', gap: 10, fontSize: 13 }}>
            <div>PermitRootLogin: <strong className="mono">{posture.permitRootLogin}</strong></div>
            <div>PasswordAuthentication: <strong className="mono">{posture.passwordAuthentication}</strong></div>
            <div>UFW Firewall: <strong className="mono">{posture.ufwStatus}</strong></div>
            <div>fail2ban: <strong className="mono">{posture.fail2banStatus}</strong></div>
            <div>Pending security updates: <strong className="mono">{posture.pendingUpdates}</strong></div>
            <div>Recent failed SSH logins: <strong className="mono">{posture.recentFailedLogins}</strong></div>
          </div>
        )}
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
                  void loadProcessesAndUnits();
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
