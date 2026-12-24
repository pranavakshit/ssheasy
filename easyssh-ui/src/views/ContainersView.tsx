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

  const [logsTarget, setLogsTarget] = useState<ContainerInfo | null>(null);
  const [logsText, setLogsText] = useState('');
  const [logsSearch, setLogsSearch] = useState('');

  const [inspectTarget, setInspectTarget] = useState<ContainerInfo | null>(null);
  const [inspectRaw, setInspectRaw] = useState('');
  const [revealEnv, setRevealEnv] = useState(false);

  const [removeTarget, setRemoveTarget] = useState<ContainerInfo | null>(null);
  const [removeConfirm, setRemoveConfirm] = useState('');

  const load = useCallback(async () => {
    if (!session?.connected) return;
    setLoading(true);
    try {
      const res = await transport.dockerList(session.sessionId, session.profile.useSudoForOps);
      setRuntime(res.runtime || 'docker');
      setContainers(res.containers);
      setErrorMsg(res.error ?? null);
      if (res.runtime === 'docker' || res.runtime === 'podman') {
        const [imgs, vols] = await transport.dockerImagesVolumes(
          session.sessionId,
          res.runtime,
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
  }, [session, transport]);

  useEffect(() => {
    if (session?.connected) load();
    else {
      setContainers([]);
      setErrorMsg(null);
    }
  }, [session?.sessionId, session?.connected, load]);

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
      <div className="page-header">
        <div>
          <h1 className="page-title" style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            Containers · {session.profile.name}
            <span className="badge badge-accent">{runtime}</span>
            <EnvBadge tag={session.profile.envTag} />
          </h1>
          <p className="page-subtitle">
            {containers.length} container{containers.length === 1 ? '' : 's'}
            {session.profile.useSudoForOps ? ' · using sudo -n' : ''}
          </p>
        </div>
        <button type="button" className="btn btn-sm" onClick={load}>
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
            {t === 'containers' ? `Containers (${containers.length})` : t === 'compose' ? `Compose (${composeGroups.length})` : t === 'images' ? 'Images' : 'Volumes'}
          </button>
        ))}
      </div>

      {subTab === 'containers' && (
        <>
          <div className="toolbar">
            <input
              className="input"
              style={{ maxWidth: 300 }}
              placeholder="Filter name, image, state..."
              value={filter}
              onChange={(e) => setFilter(e.target.value)}
            />
          </div>
          <div className="table-wrapper" tabIndex={0} role="region" aria-label="Containers">
            <table>
              <thead>
                <tr>
                  <th>Name / Image</th>
                  <th>State</th>
                  <th>CPU / Mem</th>
                  <th>Ports</th>
                  <th>Lifecycle (Start / Stop / Restart)</th>
                  <th>Tools</th>
                </tr>
              </thead>
              <tbody>
                {filtered.map((c) => {
                  const running = c.state === 'running';
                  const paused = c.state === 'paused';
                  const stateCls = running ? 'badge-dev' : paused ? 'badge-staging' : 'badge-prod';
                  const spin = (act: string) => busyKey === `${c.id}:${act}`;
                  return (
                    <tr key={c.id}>
                      <td>
                        <strong className="mono">{c.name}</strong>
                        <div className="mono" style={{ fontSize: 11, color: 'var(--text-secondary)' }}>{c.image}</div>
                      </td>
                      <td>
                        <span className={`badge ${stateCls}`}>{c.state}</span>
                        <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>{c.status}</div>
                      </td>
                      <td className="mono" style={{ fontSize: 11.5 }}>
                        {c.cpuPercent || '—'}
                        {c.memUsage ? <div style={{ color: 'var(--text-secondary)' }}>{c.memUsage}</div> : null}
                      </td>
                      <td className="mono" style={{ fontSize: 11, maxWidth: 200, overflow: 'hidden', textOverflow: 'ellipsis' }}>
                        {c.ports || '—'}
                      </td>
                      <td>
                        <div style={{ display: 'flex', gap: 4 }}>
                          <button
                            type="button"
                            className="btn btn-sm btn-success"
                            disabled={running || busyKey !== null}
                            onClick={() => runAction(c, 'start')}
                          >
                            {spin('start') ? <Loader2 size={12} className="spin" /> : <Play size={12} />}
                            Start
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm btn-danger"
                            disabled={!running && !paused || busyKey !== null}
                            onClick={() => runAction(c, 'stop')}
                          >
                            {spin('stop') ? <Loader2 size={12} className="spin" /> : <Square size={12} />}
                            Stop
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm btn-warning"
                            disabled={busyKey !== null}
                            onClick={() => runAction(c, 'restart')}
                          >
                            {spin('restart') ? <Loader2 size={12} className="spin" /> : <RotateCw size={12} />}
                            Restart
                          </button>
                        </div>
                      </td>
                      <td>
                        <div style={{ display: 'flex', gap: 4 }}>
                          <button
                            type="button"
                            className="btn btn-sm"
                            title={paused ? 'Unpause' : 'Pause'}
                            disabled={(!running && !paused) || busyKey !== null}
                            onClick={() => runAction(c, paused ? 'unpause' : 'pause')}
                          >
                            <Pause size={12} />
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm"
                            title="Shell in terminal tab"
                            disabled={!running}
                            onClick={() => {
                              const prefix = session.profile.useSudoForOps ? 'sudo -n ' : '';
                              onExecInTerminal(`${prefix}${runtime} exec -it ${c.id} /bin/sh || ${prefix}${runtime} exec -it ${c.id} /bin/bash\n`);
                            }}
                          >
                            <TerminalIcon size={12} />
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm"
                            title="Tail 200 logs"
                            onClick={async () => {
                              try {
                                const txt = await transport.dockerLogs(session.sessionId, runtime, c.id, 200, session.profile.useSudoForOps);
                                setLogsTarget(c);
                                setLogsText(txt || '(no logs)');
                                setLogsSearch('');
                              } catch (err) { onToast(String(err), 'error'); }
                            }}
                          >
                            <ScrollText size={12} />
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm"
                            title="Inspect JSON"
                            onClick={async () => {
                              try {
                                const txt = await transport.dockerInspect(session.sessionId, runtime, c.id, session.profile.useSudoForOps);
                                setInspectTarget(c);
                                setInspectRaw(txt);
                                setRevealEnv(false);
                              } catch (err) { onToast(String(err), 'error'); }
                            }}
                          >
                            <Eye size={12} />
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm btn-danger"
                            title="Remove container"
                            onClick={() => {
                              setRemoveTarget(c);
                              setRemoveConfirm('');
                            }}
                          >
                            <Trash2 size={12} />
                          </button>
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </>
      )}

      {subTab === 'compose' && (
        <div className="profile-grid">
          {composeGroups.length === 0 ? (
            <div className="empty-state">No Docker Compose projects detected.</div>
          ) : (
            composeGroups.map(([project, list]) => (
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
                          load();
                        } catch (err) { onToast(String(err), 'error'); }
                      }}
                    >
                      {act === 'up' ? 'Up -d' : act === 'restart' ? 'Restart' : 'Down'}
                    </button>
                  ))}
                </div>
              </div>
            ))
          )}
        </div>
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
                  load();
                } catch (err) { onToast(String(err), 'error'); }
              }}
            >
              Prune Unused
            </button>
          </div>
          <pre className="mono" style={{ margin: 0, fontSize: 12, overflow: 'auto' }}>{imagesRaw || '(none)'}</pre>
        </div>
      )}

      {subTab === 'volumes' && (
        <div className="card">
          <strong>Volumes</strong>
          <pre className="mono" style={{ margin: 0, fontSize: 12, overflow: 'auto' }}>{volumesRaw || '(none)'}</pre>
        </div>
      )}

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
        <pre className="mono" style={{ margin: 0, fontSize: 11.5, maxHeight: 420, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
          {filteredLogs}
        </pre>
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
        <pre className="mono" style={{ margin: 0, fontSize: 11.5, maxHeight: 460, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
          {maskInspectJson(inspectRaw, revealEnv)}
        </pre>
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
