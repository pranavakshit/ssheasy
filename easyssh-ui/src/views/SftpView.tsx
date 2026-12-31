import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowUp,
  Download,
  Edit3,
  File,
  FilePlus2,
  Folder,
  FolderPlus,
  Pause,
  Play,
  RefreshCw,
  Search,
  Shield,
  Trash2,
  Upload,
} from 'lucide-react';
import { Modal } from '../components/Modal';
import { SkeletonBox, SkeletonRegion, SkeletonRows } from '../components/Skeleton';
import type { RemoteFileEntry, TerminalTabSession } from '../platform/types';
import { getTransport } from '../platform/transport';

interface SftpViewProps {
  session: TerminalTabSession | null;
  pollSecs?: number;
  compact?: boolean;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let n = bytes / 1024;
  let idx = 0;
  while (n >= 1024 && idx < units.length - 1) {
    n /= 1024;
    idx++;
  }
  return `${n.toFixed(n < 10 ? 1 : 0)} ${units[idx]}`;
}

function joinPath(dir: string, name: string): string {
  if (dir === '/') return `/${name}`;
  return `${dir.replace(/\/+$/, '')}/${name}`;
}

function parentPath(dir: string): string {
  if (dir === '/' || dir === '.') return '/';
  const clean = dir.replace(/\/+$/, '');
  const idx = clean.lastIndexOf('/');
  return idx <= 0 ? '/' : clean.slice(0, idx);
}

function sigOf(entries: RemoteFileEntry[]): string {
  return entries.map((e) => `${e.name}:${e.size}:${e.modifiedEpoch}:${e.octalMode}:${e.isDir}`).join('|');
}

function bytesToBase64(bytes: Uint8Array): string {
  let bin = '';
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

export function SftpView({ session, pollSecs = 3, compact = false, onToast }: SftpViewProps) {
  const transport = getTransport();
  const [path, setPath] = useState('.');
  const [jumpInput, setJumpInput] = useState('.');
  const [entries, setEntries] = useState<RemoteFileEntry[]>([]);
  const [search, setSearch] = useState('');
  const [loading, setLoading] = useState(false);
  const [autoRefresh, setAutoRefresh] = useState(true);
  const [draggingOver, setDraggingOver] = useState(false);
  const [transferText, setTransferText] = useState<string | null>(null);
  const sigRef = useRef('');

  // Dialog states
  const [mkdirOpen, setMkdirOpen] = useState(false);
  const [newFileOpen, setNewFileOpen] = useState(false);
  const [nameInput, setNameInput] = useState('');
  const [renameTarget, setRenameTarget] = useState<RemoteFileEntry | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<RemoteFileEntry | null>(null);
  const [chmodTarget, setChmodTarget] = useState<RemoteFileEntry | null>(null);
  const [chmodOctal, setChmodOctal] = useState('644');
  const [editorTarget, setEditorTarget] = useState<RemoteFileEntry | null>(null);
  const [editorText, setEditorText] = useState('');
  const [editorLoading, setEditorLoading] = useState(false);
  const [editorSaving, setEditorSaving] = useState(false);

  const fileInputRef = useRef<HTMLInputElement>(null);

  const load = useCallback(
    async (targetPath: string, silent = false) => {
      if (!session?.connected) return;
      if (!silent) setLoading(true);
      try {
        const res = await transport.sftpList(session.sessionId, targetPath);
        const nextSig = sigOf(res.entries);
        setPath(res.resolvedPath);
        setJumpInput(res.resolvedPath);
        if (!silent || nextSig !== sigRef.current) {
          sigRef.current = nextSig;
          setEntries(res.entries);
        }
      } catch (err) {
        if (!silent) onToast(String(err), 'error');
      } finally {
        if (!silent) setLoading(false);
      }
    },
    [session, transport, onToast],
  );

  useEffect(() => {
    sigRef.current = '';
    setPath('.');
    if (session?.connected) load('.', false);
    else setEntries([]);
  }, [session?.sessionId, session?.connected]);

  useEffect(() => {
    if (!session?.connected || !autoRefresh || pollSecs <= 0) return;
    const id = window.setInterval(() => {
      load(path, true);
    }, pollSecs * 1000);
    return () => window.clearInterval(id);
  }, [session?.connected, autoRefresh, pollSecs, path, load]);

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    return q ? entries.filter((e) => e.name.toLowerCase().includes(q)) : entries;
  }, [entries, search]);

  const breadcrumbs = useMemo(() => {
    if (path === '/' || path === '.') return [{ label: '/', target: '/' }];
    const parts = path.split('/').filter(Boolean);
    const out = [{ label: '/', target: '/' }];
    let acc = '';
    for (const part of parts) {
      acc += `/${part}`;
      out.push({ label: part, target: acc });
    }
    return out;
  }, [path]);

  const uploadFileList = async (files: FileList | File[]) => {
    if (!session?.connected) return;
    const list = Array.from(files);
    for (let i = 0; i < list.length; i++) {
      const f = list[i];
      setTransferText(`Uploading ${f.name} (${i + 1}/${list.length}) · ${formatBytes(f.size)}`);
      try {
        const buf = new Uint8Array(await f.arrayBuffer());
        await transport.sftpUploadBytes(session.sessionId, joinPath(path, f.name), bytesToBase64(buf));
        onToast(`Uploaded ${f.name}.`, 'success');
      } catch (err) {
        onToast(`Upload failed (${f.name}): ${err}`, 'error');
      }
    }
    setTransferText(null);
    await load(path, false);
  };

  const handleDownload = async (entry: RemoteFileEntry) => {
    if (!session?.connected) return;
    setTransferText(`Downloading ${entry.name}...`);
    try {
      const b64 = await transport.sftpDownloadBytes(session.sessionId, entry.path);
      const bin = atob(b64);
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      const blob = new Blob([bytes], { type: 'application/octet-stream' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = entry.name;
      a.click();
      URL.revokeObjectURL(url);
      onToast(`Downloaded ${entry.name}.`, 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setTransferText(null);
    }
  };

  const openEditor = async (entry: RemoteFileEntry) => {
    if (!session?.connected) return;
    setEditorTarget(entry);
    setEditorText('');
    setEditorLoading(true);
    try {
      const content = await transport.sftpReadText(session.sessionId, entry.path);
      setEditorText(content);
    } catch (err) {
      onToast(String(err), 'error');
      setEditorTarget(null);
    } finally {
      setEditorLoading(false);
    }
  };

  const saveEditor = async () => {
    if (!session?.connected || !editorTarget) return;
    setEditorSaving(true);
    try {
      await transport.sftpWriteText(session.sessionId, editorTarget.path, editorText);
      onToast(`Saved ${editorTarget.name}.`, 'success');
      setEditorTarget(null);
      await load(path, false);
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setEditorSaving(false);
    }
  };

  const toggleChmodBit = (bit: number) => {
    const cur = parseInt(chmodOctal, 8);
    const next = (Number.isNaN(cur) ? 0o644 : cur) ^ bit;
    setChmodOctal(next.toString(8).padStart(3, '0'));
  };

  if (!session?.connected) {
    return (
      <div className="page-scroll">
        <div className="empty-state" style={{ marginTop: 32 }}>
          <Folder size={32} />
          <strong>No active SSH session</strong>
          <span style={{ fontSize: 12.5 }}>Connect to a host first to browse and edit files over SFTP.</span>
        </div>
      </div>
    );
  }

  return (
    <div
      className={compact ? 'sftp-compact' : 'page-scroll'}
      onDragOver={(e) => {
        e.preventDefault();
        setDraggingOver(true);
      }}
      onDragLeave={() => setDraggingOver(false)}
      onDrop={(e) => {
        e.preventDefault();
        setDraggingOver(false);
        if (e.dataTransfer.files.length > 0) uploadFileList(e.dataTransfer.files);
      }}
      style={draggingOver ? { outline: '2px dashed var(--accent)', outlineOffset: -6 } : undefined}
    >
      <div className="page-header" style={compact ? { marginBottom: 8 } : undefined}>
        <div>
          <h1 className="page-title" style={compact ? { fontSize: 15 } : undefined}>
            SFTP · {session.profile.name}
          </h1>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginTop: 2, fontSize: 11.5, color: 'var(--text-secondary)' }}>
            <span className={`status-dot ${autoRefresh ? 'ok' : 'err'}`} />
            <span>{autoRefresh ? `Live (${pollSecs}s watcher)` : 'Auto-refresh paused'}</span>
          </div>
        </div>
        <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
          <input
            ref={fileInputRef}
            type="file"
            multiple
            hidden
            onChange={(e) => {
              if (e.target.files?.length) uploadFileList(e.target.files);
              e.target.value = '';
            }}
          />
          <button type="button" className="btn btn-sm" onClick={() => setAutoRefresh((v) => !v)} title="Toggle real-time watcher">
            {autoRefresh ? <Pause size={13} /> : <Play size={13} />}
          </button>
          <button type="button" className="btn btn-sm" onClick={() => load(path, false)} title="Refresh now">
            <RefreshCw size={13} className={loading ? 'spin' : undefined} />
          </button>
          <button type="button" className="btn btn-sm" onClick={() => { setNameInput(''); setMkdirOpen(true); }} title="New folder">
            <FolderPlus size={13} />
          </button>
          <button type="button" className="btn btn-sm" onClick={() => { setNameInput(''); setNewFileOpen(true); }} title="New file">
            <FilePlus2 size={13} />
          </button>
          <button type="button" className="btn btn-primary btn-sm" onClick={() => fileInputRef.current?.click()}>
            <Upload size={13} />
            Upload
          </button>
        </div>
      </div>

      {/* Breadcrumbs & Path Jump */}
      <div className="toolbar" style={{ marginBottom: 8 }}>
        <button type="button" className="btn btn-sm" onClick={() => load(parentPath(path), false)} title="Parent directory">
          <ArrowUp size={13} />
        </button>
        <form
          style={{ flex: 1, minWidth: 160 }}
          onSubmit={(e) => {
            e.preventDefault();
            load(jumpInput, false);
          }}
        >
          <input
            className="input mono"
            style={{ padding: '4px 8px', fontSize: 12 }}
            value={jumpInput}
            onChange={(e) => setJumpInput(e.target.value)}
            aria-label="Remote path"
          />
        </form>
        <div className="search-wrap" style={{ maxWidth: 200, minWidth: 120 }}>
          <Search size={13} />
          <input
            type="search"
            className="input"
            style={{ padding: '4px 8px 4px 28px', fontSize: 12 }}
            placeholder="Filter..."
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
        </div>
      </div>

      <div className="chip-row" style={{ marginBottom: 10 }}>
        {breadcrumbs.map((b) => (
          <button key={b.target} type="button" className="chip" style={{ padding: '2px 8px', fontSize: 11.5 }} onClick={() => load(b.target, false)}>
            {b.label}
          </button>
        ))}
      </div>

      {transferText && (
        <div className="alert alert-success" style={{ marginBottom: 8, padding: '6px 10px' }}>
          <span>{transferText}</span>
        </div>
      )}

      <div className="table-wrapper" tabIndex={0} role="region" aria-label="Remote files">
        <table>
          <thead>
            <tr>
              <th>Name</th>
              {!compact && <th>Perms</th>}
              <th>Size</th>
              <th>Actions</th>
            </tr>
          </thead>
          <tbody>
            {loading && entries.length === 0 ? (
              <SkeletonRows count={7} columns={compact ? 3 : 4} />
            ) : (
              filtered.map((entry) => (
              <tr key={entry.path}>
                <td>
                  <button
                    type="button"
                    className="btn btn-ghost btn-sm"
                    style={{ padding: '2px 4px', fontWeight: entry.isDir ? 600 : 400 }}
                    onClick={() => (entry.isDir ? load(entry.path, false) : openEditor(entry))}
                  >
                    {entry.isDir ? (
                      <Folder size={14} color="var(--accent)" />
                    ) : (
                      <File size={14} color="var(--text-secondary)" />
                    )}
                    <span className="mono">{entry.name}</span>
                  </button>
                </td>
                {!compact && (
                  <td className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)' }}>
                    {entry.permissions} ({entry.octalMode})
                  </td>
                )}
                <td className="mono" style={{ fontSize: 11.5 }}>
                  {entry.isDir ? '—' : formatBytes(entry.size)}
                </td>
                <td>
                  <div style={{ display: 'flex', gap: 2 }}>
                    {!entry.isDir && (
                      <>
                        <button type="button" className="btn btn-ghost btn-icon" title="Edit file" onClick={() => openEditor(entry)}>
                          <Edit3 size={13} />
                        </button>
                        <button type="button" className="btn btn-ghost btn-icon" title="Download" onClick={() => handleDownload(entry)}>
                          <Download size={13} />
                        </button>
                      </>
                    )}
                    <button
                      type="button"
                      className="btn btn-ghost btn-icon"
                      title="Rename"
                      onClick={() => {
                        setRenameTarget(entry);
                        setNameInput(entry.name);
                      }}
                    >
                      <span style={{ fontSize: 11 }}>Aa</span>
                    </button>
                    <button
                      type="button"
                      className="btn btn-ghost btn-icon"
                      title="Chmod permissions"
                      onClick={() => {
                        setChmodTarget(entry);
                        setChmodOctal(entry.octalMode || '644');
                      }}
                    >
                      <Shield size={13} />
                    </button>
                    <button type="button" className="btn btn-ghost btn-icon" title="Delete" onClick={() => setDeleteTarget(entry)}>
                      <Trash2 size={13} />
                    </button>
                  </div>
                </td>
              </tr>
            ))
            )}
            {!(loading && entries.length === 0) && filtered.length === 0 && (
              <tr>
                <td colSpan={compact ? 3 : 4} style={{ textAlign: 'center', color: 'var(--text-muted)', padding: 24 }}>
                  Empty directory (drop files here to upload)
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>

      {/* Mkdir Modal */}
      <Modal
        open={mkdirOpen}
        title="New Folder"
        onClose={() => setMkdirOpen(false)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setMkdirOpen(false)}>Cancel</button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={async () => {
                if (!nameInput.trim()) return;
                try {
                  await transport.sftpMkdir(session.sessionId, joinPath(path, nameInput.trim()));
                  setMkdirOpen(false);
                  await load(path, false);
                } catch (err) {
                  onToast(String(err), 'error');
                }
              }}
            >
              Create
            </button>
          </>
        }
      >
        <input className="input mono" placeholder="folder-name" value={nameInput} onChange={(e) => setNameInput(e.target.value)} autoFocus />
      </Modal>

      {/* New File Modal */}
      <Modal
        open={newFileOpen}
        title="New Empty File"
        onClose={() => setNewFileOpen(false)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setNewFileOpen(false)}>Cancel</button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={async () => {
                if (!nameInput.trim()) return;
                try {
                  await transport.sftpWriteText(session.sessionId, joinPath(path, nameInput.trim()), '');
                  setNewFileOpen(false);
                  await load(path, false);
                } catch (err) {
                  onToast(String(err), 'error');
                }
              }}
            >
              Create
            </button>
          </>
        }
      >
        <input className="input mono" placeholder="config.env" value={nameInput} onChange={(e) => setNameInput(e.target.value)} autoFocus />
      </Modal>

      {/* Rename Modal */}
      <Modal
        open={Boolean(renameTarget)}
        title="Rename"
        onClose={() => setRenameTarget(null)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setRenameTarget(null)}>Cancel</button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={async () => {
                if (!renameTarget || !nameInput.trim()) return;
                try {
                  await transport.sftpRename(session.sessionId, renameTarget.path, joinPath(parentPath(renameTarget.path), nameInput.trim()));
                  setRenameTarget(null);
                  await load(path, false);
                } catch (err) {
                  onToast(String(err), 'error');
                }
              }}
            >
              Rename
            </button>
          </>
        }
      >
        <input className="input mono" value={nameInput} onChange={(e) => setNameInput(e.target.value)} autoFocus />
      </Modal>

      {/* Delete Modal */}
      <Modal
        open={Boolean(deleteTarget)}
        title="Delete Remote Entry"
        onClose={() => setDeleteTarget(null)}
        footer={
          <>
            <button type="button" className="btn" autoFocus onClick={() => setDeleteTarget(null)}>Cancel</button>
            <button
              type="button"
              className="btn btn-danger"
              onClick={async () => {
                if (!deleteTarget) return;
                try {
                  await transport.sftpDelete(session.sessionId, deleteTarget.path, deleteTarget.isDir, deleteTarget.isDir);
                  setDeleteTarget(null);
                  await load(path, false);
                  onToast(`Deleted ${deleteTarget.name}.`, 'success');
                } catch (err) {
                  onToast(String(err), 'error');
                }
              }}
            >
              Delete
            </button>
          </>
        }
      >
        {deleteTarget && (
          <p style={{ margin: 0 }}>
            Permanently delete <code>{deleteTarget.path}</code>
            {deleteTarget.isDir ? ' and all its contents recursively?' : '?'}
          </p>
        )}
      </Modal>

      {/* Chmod Modal */}
      <Modal
        open={Boolean(chmodTarget)}
        title={`Permissions — ${chmodTarget?.name ?? ''}`}
        onClose={() => setChmodTarget(null)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setChmodTarget(null)}>Cancel</button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={async () => {
                if (!chmodTarget) return;
                try {
                  await transport.sftpChmod(session.sessionId, chmodTarget.path, chmodOctal);
                  setChmodTarget(null);
                  await load(path, false);
                  onToast(`Updated permissions to ${chmodOctal}.`, 'success');
                } catch (err) {
                  onToast(String(err), 'error');
                }
              }}
            >
              Apply
            </button>
          </>
        }
      >
        <div className="field">
          <label htmlFor="chmod-oct">Octal Mode</label>
          <input id="chmod-oct" className="input mono" value={chmodOctal} onChange={(e) => setChmodOctal(e.target.value.slice(0, 4))} />
        </div>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 8, fontSize: 12.5 }}>
          {(['Owner', 'Group', 'Other'] as const).map((grp, gi) => {
            const shift = (2 - gi) * 3;
            const cur = parseInt(chmodOctal, 8) || 0;
            return (
              <div key={grp} className="card" style={{ padding: 10, gap: 6 }}>
                <strong>{grp}</strong>
                {(['Read', 'Write', 'Exec'] as const).map((lbl, bi) => {
                  const bit = 1 << (shift + (2 - bi));
                  return (
                    <label key={lbl} className="checkbox-row">
                      <input type="checkbox" checked={(cur & bit) !== 0} onChange={() => toggleChmodBit(bit)} />
                      {lbl}
                    </label>
                  );
                })}
              </div>
            );
          })}
        </div>
      </Modal>

      {/* Inline Remote Text Editor Modal */}
      <Modal
        open={Boolean(editorTarget)}
        title={`Edit — ${editorTarget?.path ?? ''}`}
        onClose={() => setEditorTarget(null)}
        width="min(840px, calc(100vw - 32px))"
        footer={
          <>
            <button type="button" className="btn" onClick={() => editorTarget && openEditor(editorTarget)}>Reload</button>
            <button type="button" className="btn" onClick={() => setEditorTarget(null)}>Close</button>
            <button type="button" className="btn btn-primary" disabled={editorSaving} onClick={saveEditor}>
              Save File
            </button>
          </>
        }
      >
        <SkeletonRegion label="Loading remote file contents" busy={editorLoading}>
          {editorLoading ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10, minHeight: 240, padding: 8 }}>
              <SkeletonBox width="88%" height={13} />
              <SkeletonBox width="72%" height={13} />
              <SkeletonBox width="94%" height={13} />
              <SkeletonBox width="60%" height={13} />
              <SkeletonBox width="82%" height={13} />
              <SkeletonBox width="54%" height={13} />
            </div>
          ) : (
            <textarea
              className="textarea mono"
              style={{ minHeight: 380, fontSize: 12.5, lineHeight: 1.45 }}
              value={editorText}
              onChange={(e) => setEditorText(e.target.value)}
              spellCheck={false}
            />
          )}
        </SkeletonRegion>
      </Modal>
    </div>
  );
}
