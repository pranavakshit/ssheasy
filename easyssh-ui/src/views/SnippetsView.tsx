import { useState } from 'react';
import { FileCode2, Play, Plus, Trash2, ArrowRightToLine } from 'lucide-react';
import { Modal } from '../components/Modal';
import type { Snippet, TerminalTabSession } from '../platform/types';

interface SnippetsViewProps {
  session: TerminalTabSession | null;
  onSendToTerminal: (text: string) => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

const STARTER_SNIPPETS: Snippet[] = [
  { id: '1', title: 'Disk Usage Top 10', group: 'Diagnostics', command: 'du -sh * 2>/dev/null | sort -hr | head -n 10' },
  { id: '2', title: 'Docker Running Stats', group: 'Docker', command: 'docker ps --format "table {{.Names}}\\t{{.Status}}\\t{{.Ports}}"' },
  { id: '3', title: 'Recent SSH Auth Errors', group: 'Security', command: 'grep "Failed password" /var/log/auth.log | tail -n 20' },
];

export function SnippetsView({ session, onSendToTerminal, onToast }: SnippetsViewProps) {
  const [snippets, setSnippets] = useState<Snippet[]>(STARTER_SNIPPETS);
  const [open, setOpen] = useState(false);
  const [title, setTitle] = useState('');
  const [group, setGroup] = useState('General');
  const [cmd, setCmd] = useState('');

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title">Command Snippets</h1>
          <p className="page-subtitle">Reusable shell commands — insert for editing or execute directly in your active terminal.</p>
        </div>
        <button type="button" className="btn btn-primary btn-sm" onClick={() => { setTitle(''); setCmd(''); setOpen(true); }}>
          <Plus size={14} /> New Snippet
        </button>
      </div>

      <div className="profile-grid">
        {snippets.map((s) => (
          <article key={s.id} className="card">
            <div className="card-header">
              <div>
                <h2 className="card-title"><FileCode2 size={14} /> {s.title}</h2>
                <span className="badge badge-neutral" style={{ marginTop: 4 }}>{s.group}</span>
              </div>
              <button type="button" className="btn btn-ghost btn-icon" onClick={() => setSnippets((prev) => prev.filter((x) => x.id !== s.id))}>
                <Trash2 size={14} />
              </button>
            </div>
            <pre className="mono" style={{ margin: 0, fontSize: 12, padding: 8, background: 'var(--bg-canvas)', borderRadius: 6, overflow: 'auto' }}>
              {s.command}
            </pre>
            <div className="card-actions">
              <button
                type="button"
                className="btn btn-sm"
                disabled={!session?.connected}
                onClick={() => {
                  onSendToTerminal(s.command);
                  onToast(`Inserted "${s.title}".`, 'info');
                }}
              >
                <ArrowRightToLine size={13} /> Insert
              </button>
              <button
                type="button"
                className="btn btn-primary btn-sm"
                disabled={!session?.connected}
                onClick={() => {
                  onSendToTerminal(s.command + '\n');
                  onToast(`Ran "${s.title}".`, 'success');
                }}
              >
                <Play size={13} /> Run
              </button>
            </div>
          </article>
        ))}
      </div>

      <Modal
        open={open}
        title="New Snippet"
        onClose={() => setOpen(false)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setOpen(false)}>Cancel</button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={() => {
                if (!title.trim() || !cmd.trim()) return;
                setSnippets((prev) => [...prev, { id: crypto.randomUUID(), title: title.trim(), group: group.trim() || 'General', command: cmd }]);
                setOpen(false);
              }}
            >
              Save
            </button>
          </>
        }
      >
        <div className="field"><label htmlFor="snip-t">Title</label><input id="snip-t" className="input" value={title} onChange={(e) => setTitle(e.target.value)} autoFocus /></div>
        <div className="field"><label htmlFor="snip-g">Group</label><input id="snip-g" className="input" value={group} onChange={(e) => setGroup(e.target.value)} /></div>
        <div className="field"><label htmlFor="snip-c">Command</label><textarea id="snip-c" className="textarea mono" value={cmd} onChange={(e) => setCmd(e.target.value)} /></div>
      </Modal>
    </div>
  );
}
