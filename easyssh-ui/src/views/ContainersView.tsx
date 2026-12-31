import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Box,
  Copy,
  Eye,
  EyeOff,
  Loader2,
  Pause,
  Play,
  RefreshCw,
  RotateCw,
  ScrollText,
  Square,
  Terminal as TerminalIcon,
  Trash2,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { Modal } from '../components/Modal';
import { SkeletonBox, SkeletonCard, SkeletonRegion } from '../components/Skeleton';
import type { ContainerInfo, TerminalTabSession } from '../platform/types';
import { getTransport } from '../platform/transport';

interface ContainersViewProps {
  session: TerminalTabSession | null;
  onExecInTerminal: (cmd: string) => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

type SubTab = 'containers' | 'compose' | 'images' | 'volumes';

function maskInspectJson(raw: string, revealEnv: boolean): string {
  if (revealEnv) return raw;
  try {
    const parsed = JSON.parse(raw);
    const items = Array.isArray(parsed) ? parsed : [parsed];
    for (const item of items) {
      const env = item?.Config?.Env;
      if (Array.isArray(env)) {
        item.Config.Env = env.map((line: string) => {
          const i = line.indexOf('=');
          return i > 0 ? `${line.slice(0, i)}=••••••••` : line;
        });
      }
    }
    return JSON.stringify(parsed, null, 2);
  } catch {
    return raw;
  }
}

export function ContainersView({ session, onExecInTerminal, onToast }: ContainersViewProps) {
  const transport = getTransport();
  const [subTab, setSubTab] = useState<SubTab>('containers');
  const [runtime, setRuntime] = useState('docker');
  const [containers, setContainers] = useState<ContainerInfo[]>([]);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [busyKey, setBusyKey] = useState<string | null>(null);
  const [filter, setFilter] = useState('');

  const [imagesRaw, setImagesRaw] = useState('');
  const [volumesRaw, setVolumesRaw] = useState('');

  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [previewLogs, setPreviewLogs] = useState('');
  const [previewLogsLoading, setPreviewLogsLoading] = useState(false);

  const [detailTarget, setDetailTarget] = useState<ContainerInfo | null>(null);
  const [logsTarget, setLogsTarget] = useState<ContainerInfo | null>(null);
  const [logsText, setLogsText] = useState('');
  const [logsLoading, setLogsLoading] = useState(false);
  const [logsSearch, setLogsSearch] = useState('');

  const [inspectTarget, setInspectTarget] = useState<ContainerInfo | null>(null);
  const [inspectRaw, setInspectRaw] = useState('');
  const [inspectLoading, setInspectLoading] = useState(false);
  const [revealEnv, setRevealEnv] = useState(false);

  const [removeTarget, setRemoveTarget] = useState<ContainerInfo | null>(null);
  const [removeConfirm, setRemoveConfirm] = useState('');

  const loadPreviewLogs = useCallback(
    async (rt: string, c: ContainerInfo) => {
      if (!session?.connected) return;
      setSelectedId(c.id);
      setPreviewLogsLoading(true);
      try {
        const txt = await transport.dockerLogs(session.sessionId, rt, c.id, 60, session.profile.useSudoForOps);
        setPreviewLogs(txt || '(no logs yet)');
      } catch (err) {
        setPreviewLogs(`Unable to load logs: ${String(err)}`);
      } finally {
        setPreviewLogsLoading(false);
      }
    },
    [session, transport],
  );

  const load = useCallback(async () => {
    if (!session?.connected) return;
    setLoading(true);
    try {
      const res = await transport.dockerList(session.sessionId, session.profile.useSudoForOps);
      const rt = res.runtime || 'docker';
      setRuntime(rt);
      setContainers(res.containers);
      setErrorMsg(res.error ?? null);
      if (res.containers.length > 0 && !selectedId) {
        const firstRunning = res.containers.find((x) => x.state === 'running') ?? res.containers[0];
        void loadPreviewLogs(rt, firstRunning);
      }
      if (rt === 'docker' || rt === 'podman') {
        const [imgs, vols] = await transport.dockerImagesVolumes(
          session.sessionId,
          rt,
          session.profile.useSudoForOps,
        );
        setImagesRaw(imgs);
        setVolumesRaw(vols);
      }
    } catch (err) {
      setErrorMsg(String(err));
    } finally {
      setLoading(false);
    }
  }, [session, transport, selectedId, loadPreviewLogs]);

  useEffect(() => {
    if (session?.connected) {
      void load();
    } else {
      setContainers([]);
      setErrorMsg(null);
      setSelectedId(null);
      setPreviewLogs('');
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session?.sessionId, session?.connected]);

  const runAction = async (
    c: ContainerInfo,
    action: 'start' | 'stop' | 'restart' | 'pause' | 'unpause' | 'rm',
  ) => {
    if (!session?.connected) return;
    const key = `${c.id}:${action}`;
    setBusyKey(key);
    try {
      await transport.dockerAction(session.sessionId, runtime, c.id, action, session.profile.useSudoForOps);
      onToast(`${action.toUpperCase()} sent to ${c.name}.`, 'success');
      await load();
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusyKey(null);
    }
  };

  const openLogsModal = async (c: ContainerInfo) => {
    if (!session?.connected) return;
    setLogsTarget(c);
    setLogsText('');
    setLogsSearch('');
    setLogsLoading(true);
    try {
      const txt = await transport.dockerLogs(session.sessionId, runtime, c.id, 200, session.profile.useSudoForOps);
      setLogsText(txt || '(no logs)');
    } catch (err) {
      setLogsText(`Error: ${String(err)}`);
    } finally {
      setLogsLoading(false);
    }
  };

  const openInspectModal = async (c: ContainerInfo) => {
    if (!session?.connected) return;
    setInspectTarget(c);
    setInspectRaw('');
    setRevealEnv(false);
    setInspectLoading(true);
    try {
      const txt = await transport.dockerInspect(session.sessionId, runtime, c.id, session.profile.useSudoForOps);
      setInspectRaw(txt);
    } catch (err) {
      setInspectRaw(`Error: ${String(err)}`);
    } finally {
      setInspectLoading(false);
    }
  };

  const openExecShell = (c: ContainerInfo) => {
    const prefix = session?.profile.useSudoForOps ? 'sudo -n ' : '';
    onExecInTerminal(`${prefix}${runtime} exec -it ${c.id} /bin/sh || ${prefix}${runtime} exec -it ${c.id} /bin/bash\n`);
  };

  const filtered = useMemo(() => {
    const q = filter.trim().toLowerCase();
    return q
      ? containers.filter((c) => c.name.toLowerCase().includes(q) || c.image.toLowerCase().includes(q) || c.state.includes(q))
      : containers;
  }, [containers, filter]);

  const composeGroups = useMemo(() => {
    const map = new Map<string, ContainerInfo[]>();
    for (const c of containers) {
      if (c.composeProject) {
        map.set(c.composeProject, [...(map.get(c.composeProject) ?? []), c]);
      }
    }
    return [...map.entries()];
  }, [containers]);

  const filteredLogs = useMemo(() => {
    if (!logsSearch.trim()) return logsText;
    const q = logsSearch.toLowerCase();
    return logsText
      .split('\n')
      .filter((line) => line.toLowerCase().includes(q))
      .join('\n');
  }, [logsText, logsSearch]);

  const selectedContainer = useMemo(
    () => containers.find((c) => c.id === selectedId) ?? filtered[0] ?? null,
    [containers, selectedId, filtered],
  );

  if (!session?.connected) {
    return (
      <div className="page-scroll">
        <div className="empty-state" style={{ marginTop: 40 }}>
          <Box size={32} />
          <strong>Connect to a host to manage containers</strong>
          <span style={{ fontSize: 12.5 }}>Auto-detects Docker or Podman with per-profile sudo -n control.</span>
        </div>
      </div>
    );
  }

  return (
    <div className="page-scroll">
      <div className="page-header" style={{ marginBottom: 12 }}>
        <div>
          <h1 className="page-title" style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            Containers · {session.profile.name}
            <span className="badge badge-accent">{runtime}</span>
            <EnvBadge tag={session.profile.envTag} />
          </h1>
          <p className="page-subtitle">
            {loading && containers.length === 0
              ? 'Querying container runtime…'
              : `${containers.length} container${containers.length === 1 ? '' : 's'}${session.profile.useSudoForOps ? ' · using sudo -n' : ''} · Click any card for full details`}
          </p>
        </div>
        <button type="button" className="btn btn-sm" onClick={() => void load()}>
          <RefreshCw size={13} className={loading ? 'spin' : undefined} />
          Refresh
        </button>
      </div>

      {errorMsg && (
        <div className="alert alert-warning" style={{ marginBottom: 14 }}>
          <span>{errorMsg}</span>
        </div>
      )}

      <div className="segmented" style={{ marginBottom: 14 }}>
        {(['containers', 'compose', 'images', 'volumes'] as SubTab[]).map((t) => (
          <button key={t} type="button" className={subTab === t ? 'active' : ''} onClick={() => setSubTab(t)}>
            {t === 'containers'
              ? `Containers (${containers.length})`
              : t === 'compose'
                ? `Compose Stacks (${composeGroups.length})`
                : t === 'images'
                  ? 'Images'
                  : 'Volumes'}
          </button>
        ))}
      </div>

      {/* ─── Win / 09: Single-Row Container Cards + Inline Live Logs Card ─── */}
      {subTab === 'containers' && (
        <>
          <div className="toolbar" style={{ marginBottom: 10 }}>
            <input
              className="input"
              style={{ maxWidth: 300 }}
              placeholder="Filter name, image, state..."
              value={filter}
              onChange={(e) => setFilter(e.target.value)}
            />
          </div>

          <SkeletonRegion label="Loading Docker and Podman containers" busy={loading && containers.length === 0}>
            {loading && containers.length === 0 ? (
              <div className="ctr-card-list">
                {Array.from({ length: 5 }).map((_, idx) => (
                  <div key={idx} className="ctr-row-card" style={{ cursor: 'default' }}>
                    <div className="ctr-row-left" style={{ gap: 8 }}>
                      <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
                        <SkeletonBox width={150} height={15} />
                        <SkeletonBox width={62} height={20} radius={999} />
                        <SkeletonBox width={54} height={12} />
                      </div>
                      <SkeletonBox width="58%" height={12} />
                    </div>
                    <div className="ctr-row-right">
                      <SkeletonBox width={64} height={14} />
                      <SkeletonBox width={64} height={14} />
                      <SkeletonBox width={54} height={26} radius={6} />
                      <SkeletonBox width={54} height={26} radius={6} />
                      <SkeletonBox width={58} height={26} radius={6} />
                      <SkeletonBox width={68} height={26} radius={6} />
                    </div>
                  </div>
                ))}
              </div>
            ) : filtered.length === 0 ? (
              <div className="empty-state">No containers found.</div>
            ) : (
              <div className="ctr-card-list">
                {filtered.map((c) => {
                  const running = c.state === 'running';
                  const paused = c.state === 'paused';
                  const stateCls = running ? 'badge-dev' : paused ? 'badge-staging' : 'badge-prod';
                  const spin = (act: string) => busyKey === `${c.id}:${act}`;
                  return (
                    <div
                      key={c.id}
                      className={`ctr-row-card ${selectedId === c.id ? 'selected' : ''}`}
                      role="button"
                      tabIndex={0}
                      onClick={() => {
                        void loadPreviewLogs(runtime, c);
                        setDetailTarget(c);
                      }}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault();
                          void loadPreviewLogs(runtime, c);
                          setDetailTarget(c);
                        }
                      }}
                    >
                      <div className="ctr-row-left">
                        <div className="ctr-row-title">
                          <strong className="mono" style={{ fontSize: 13.5 }}>{c.name}</strong>
                          <span className={`badge ${stateCls}`}>{c.state}</span>
                          <span className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)' }}>
                            {c.status}
                          </span>
                        </div>
                        <div className="ctr-row-meta mono">
                          {c.image}
                          {c.ports ? ` · ${c.ports}` : ''}
                        </div>
                      </div>

                      <div className="ctr-row-right" onClick={(e) => e.stopPropagation()}>
                        <span className="ctr-stat-pill mono">
                          CPU <strong>{c.cpuPercent || '—'}</strong>
                        </span>
                        <span className="ctr-stat-pill mono">
                          MEM <strong>{c.memUsage ? c.memUsage.split('/')[0].trim() : '—'}</strong>
                        </span>
                        <button
                          type="button"
                          className="btn btn-sm btn-primary"
                          disabled={!running}
                          onClick={() => openExecShell(c)}
                        >
                          Shell
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm"
                          onClick={() => {
                            void loadPreviewLogs(runtime, c);
                            void openLogsModal(c);
                          }}
                        >
                          Logs
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm"
                          onClick={() => void openInspectModal(c)}
                        >
                          Inspect
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm btn-success"
                          title="Start"
                          disabled={running || busyKey !== null}
                          onClick={() => void runAction(c, 'start')}
                        >
                          {spin('start') ? <Loader2 size={12} className="spin" /> : <Play size={12} />}
                          Start
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm btn-danger"
                          title="Stop"
                          disabled={(!running && !paused) || busyKey !== null}
                          onClick={() => void runAction(c, 'stop')}
                        >
                          {spin('stop') ? <Loader2 size={12} className="spin" /> : <Square size={12} />}
                          Stop
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm btn-warning"
                          title="Restart"
                          disabled={busyKey !== null}
                          onClick={() => void runAction(c, 'restart')}
                        >
                          {spin('restart') ? <Loader2 size={12} className="spin" /> : <RotateCw size={12} />}
                          Restart
                        </button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </SkeletonRegion>

          {/* Inline Live Logs Preview (Win / 09 bottom panel) */}
          {selectedContainer && (
            <div className="ctr-live-logs">
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  <strong className="mono" style={{ fontSize: 12.5 }}>
                    Live Logs — {selectedContainer.name} (tail 60)
                  </strong>
                  <span className="badge badge-dev">FOLLOW ON</span>
                </div>
                <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
                  <button
                    type="button"
                    className="btn btn-ghost btn-sm"
                    onClick={() => void loadPreviewLogs(runtime, selectedContainer)}
                  >
                    <RefreshCw size={12} className={previewLogsLoading ? 'spin' : undefined} /> Reload
                  </button>
                  <button
                    type="button"
                    className="btn btn-ghost btn-sm"
                    style={{ color: 'var(--accent)' }}
                    disabled={selectedContainer.state !== 'running'}
                    onClick={() => openExecShell(selectedContainer)}
                  >
                    Open Exec Shell →
                  </button>
                </div>
              </div>
              <SkeletonRegion label="Loading container logs preview" busy={previewLogsLoading}>
                {previewLogsLoading ? (
                  <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                    <SkeletonBox width="88%" height={11} />
                    <SkeletonBox width="72%" height={11} />
                    <SkeletonBox width="94%" height={11} />
                  </div>
                ) : (
                  <pre className="mono ops-journal-pre" style={{ maxHeight: 165 }}>
                    {previewLogs || '(no logs yet)'}
                  </pre>
                )}
              </SkeletonRegion>
            </div>
          )}
        </>
      )}

      {subTab === 'compose' && (
        <SkeletonRegion label="Loading Compose stacks" busy={loading && containers.length === 0}>
          {loading && containers.length === 0 ? (
            <div className="profile-grid">
              <SkeletonCard lines={3} />
              <SkeletonCard lines={3} />
            </div>
          ) : composeGroups.length === 0 ? (
            <div className="empty-state">No Docker Compose projects detected.</div>
          ) : (
            <div className="profile-grid">
              {composeGroups.map(([project, list]) => (
                <div key={project} className="card">
                  <div className="card-header">
                    <strong className="mono">{project}</strong>
                    <span className="badge badge-neutral">{list.length} svc</span>
                  </div>
                  <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                    {list.map((c) => `${c.name} (${c.state})`).join(', ')}
                  </div>
                  <div className="card-actions">
                    {(['up', 'restart', 'down'] as const).map((act) => (
                      <button
                        key={act}
                        type="button"
                        className={`btn btn-sm ${act === 'down' ? 'btn-danger' : act === 'up' ? 'btn-success' : 'btn-warning'}`}
                        onClick={async () => {
                          try {
                            await transport.dockerComposeAction(session.sessionId, project, act, session.profile.useSudoForOps);
                            onToast(`Compose ${act} executed for ${project}.`, 'success');
                            void load();
                          } catch (err) { onToast(String(err), 'error'); }
                        }}
                      >
                        {act === 'up' ? 'Up -d' : act === 'restart' ? 'Restart' : 'Down'}
                      </button>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          )}
        </SkeletonRegion>
      )}

      {subTab === 'images' && (
        <div className="card">
          <div className="card-header">
            <strong>Images</strong>
            <button
              type="button"
              className="btn btn-sm btn-warning"
              onClick={async () => {
                try {
                  const out = await transport.dockerPruneImages(session.sessionId, runtime, session.profile.useSudoForOps);
                  onToast(out.trim().slice(0, 120) || 'Pruned dangling images.', 'success');
                  void load();
                } catch (err) { onToast(String(err), 'error'); }
              }}
            >
              Prune Unused
            </button>
          </div>
          <SkeletonRegion label="Loading container images" busy={loading && !imagesRaw}>
            {loading && !imagesRaw ? (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                <SkeletonBox width="78%" height={13} />
                <SkeletonBox width="64%" height={13} />
                <SkeletonBox width="72%" height={13} />
              </div>
            ) : (
              <pre className="mono" style={{ margin: 0, fontSize: 12, overflow: 'auto' }}>{imagesRaw || '(none)'}</pre>
            )}
          </SkeletonRegion>
        </div>
      )}

      {subTab === 'volumes' && (
        <div className="card">
          <strong>Volumes</strong>
          <SkeletonRegion label="Loading container volumes" busy={loading && !volumesRaw}>
            {loading && !volumesRaw ? (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                <SkeletonBox width="68%" height={13} />
                <SkeletonBox width="56%" height={13} />
              </div>
            ) : (
              <pre className="mono" style={{ margin: 0, fontSize: 12, overflow: 'auto' }}>{volumesRaw || '(none)'}</pre>
            )}
          </SkeletonRegion>
        </div>
      )}

      {/* Centered Container Detail Overlay */}
      <Modal
        open={Boolean(detailTarget)}
        title={`Container · ${detailTarget?.name ?? ''}`}
        onClose={() => setDetailTarget(null)}
        width="min(700px, calc(100vw - 32px))"
        footer={<button type="button" className="btn btn-primary" onClick={() => setDetailTarget(null)}>Close</button>}
      >
        {detailTarget && (() => {
          const c = detailTarget;
          const running = c.state === 'running';
          const paused = c.state === 'paused';
          return (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
                <span className={`badge ${running ? 'badge-dev' : paused ? 'badge-staging' : 'badge-prod'}`}>{c.state}</span>
                <span className="mono" style={{ fontSize: 12, color: 'var(--text-secondary)' }}>{c.status}</span>
                {c.composeProject && <span className="badge badge-neutral">compose: {c.composeProject}</span>}
              </div>
              <div className="mono" style={{ fontSize: 12, display: 'grid', gap: 5 }}>
                <div>ID: <strong>{c.id}</strong></div>
                <div>Image: <strong>{c.image}</strong></div>
                <div>Ports: <strong>{c.ports || '—'}</strong></div>
                <div>CPU / MEM: <strong>{c.cpuPercent || '—'} / {c.memUsage || '—'}</strong></div>
              </div>
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                <button type="button" className="btn btn-sm btn-success" disabled={running || busyKey !== null} onClick={() => void runAction(c, 'start')}>
                  <Play size={12} /> Start
                </button>
                <button type="button" className="btn btn-sm btn-danger" disabled={(!running && !paused) || busyKey !== null} onClick={() => void runAction(c, 'stop')}>
                  <Square size={12} /> Stop
                </button>
                <button type="button" className="btn btn-sm btn-warning" disabled={busyKey !== null} onClick={() => void runAction(c, 'restart')}>
                  <RotateCw size={12} /> Restart
                </button>
                <button type="button" className="btn btn-sm" disabled={(!running && !paused) || busyKey !== null} onClick={() => void runAction(c, paused ? 'unpause' : 'pause')}>
                  <Pause size={12} /> {paused ? 'Unpause' : 'Pause'}
                </button>
                <button type="button" className="btn btn-sm btn-primary" disabled={!running} onClick={() => { openExecShell(c); setDetailTarget(null); }}>
                  <TerminalIcon size={12} /> Exec Shell
                </button>
                <button type="button" className="btn btn-sm" onClick={() => { void openLogsModal(c); setDetailTarget(null); }}>
                  <ScrollText size={12} /> Full Logs
                </button>
                <button type="button" className="btn btn-sm" onClick={() => { void openInspectModal(c); setDetailTarget(null); }}>
                  <Eye size={12} /> Inspect JSON
                </button>
                <button type="button" className="btn btn-sm btn-danger" onClick={() => { setRemoveTarget(c); setRemoveConfirm(''); setDetailTarget(null); }}>
                  <Trash2 size={12} /> Remove
                </button>
              </div>
            </div>
          );
        })()}
      </Modal>

      <Modal
        open={Boolean(logsTarget)}
        title={`Logs (tail 200) · ${logsTarget?.name ?? ''}`}
        onClose={() => setLogsTarget(null)}
        width="min(860px, calc(100vw - 32px))"
        footer={
          <>
            <button type="button" className="btn" onClick={() => navigator.clipboard.writeText(filteredLogs).then(() => onToast('Logs copied.', 'success'))}>
              <Copy size={13} /> Copy
            </button>
            <button type="button" className="btn" onClick={() => setLogsTarget(null)}>Close</button>
          </>
        }
      >
        <input className="input" placeholder="Search logs..." value={logsSearch} onChange={(e) => setLogsSearch(e.target.value)} />
        <SkeletonRegion label="Loading container logs" busy={logsLoading}>
          {logsLoading ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <SkeletonBox width="92%" height={12} />
              <SkeletonBox width="78%" height={12} />
              <SkeletonBox width="88%" height={12} />
              <SkeletonBox width="62%" height={12} />
            </div>
          ) : (
            <pre className="mono" style={{ margin: 0, fontSize: 11.5, maxHeight: 420, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
              {filteredLogs}
            </pre>
          )}
        </SkeletonRegion>
      </Modal>

      <Modal
        open={Boolean(inspectTarget)}
        title={`Inspect · ${inspectTarget?.name ?? ''}`}
        onClose={() => setInspectTarget(null)}
        width="min(860px, calc(100vw - 32px))"
        footer={
          <>
            <button type="button" className="btn" onClick={() => setRevealEnv((v) => !v)}>
              {revealEnv ? <EyeOff size={13} /> : <Eye size={13} />}
              {revealEnv ? 'Mask Env Vars' : 'Reveal Env Vars'}
            </button>
            <button type="button" className="btn" onClick={() => setInspectTarget(null)}>Close</button>
          </>
        }
      >
        <SkeletonRegion label="Loading container inspect JSON" busy={inspectLoading}>
          {inspectLoading ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <SkeletonBox width="84%" height={12} />
              <SkeletonBox width="66%" height={12} />
              <SkeletonBox width="90%" height={12} />
              <SkeletonBox width="52%" height={12} />
            </div>
          ) : (
            <pre className="mono" style={{ margin: 0, fontSize: 11.5, maxHeight: 460, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
              {maskInspectJson(inspectRaw, revealEnv)}
            </pre>
          )}
        </SkeletonRegion>
      </Modal>

      <Modal
        open={Boolean(removeTarget)}
        title={`Remove Container — ${removeTarget?.name ?? ''}`}
        onClose={() => setRemoveTarget(null)}
        footer={
          <>
            <button type="button" className="btn" autoFocus onClick={() => setRemoveTarget(null)}>Cancel</button>
            <button
              type="button"
              className="btn btn-danger"
              disabled={Boolean(session.profile.envTag === 'prod' && removeConfirm !== session.profile.host)}
              onClick={async () => {
                if (!removeTarget) return;
                await runAction(removeTarget, 'rm');
                setRemoveTarget(null);
              }}
            >
              Remove
            </button>
          </>
        }
      >
        <p style={{ margin: 0 }}>Force remove container <code>{removeTarget?.name}</code>?</p>
        {session.profile.envTag === 'prod' && (
          <>
            <div className="alert alert-danger">PROD host: type <code>{session.profile.host}</code> to confirm.</div>
            <input className="input mono" value={removeConfirm} onChange={(e) => setRemoveConfirm(e.target.value)} placeholder={session.profile.host} />
          </>
        )}
      </Modal>
    </div>
  );
}
