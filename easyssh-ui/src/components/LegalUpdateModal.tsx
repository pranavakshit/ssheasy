import { ExternalLink, FileText, LogOut, ShieldCheck } from 'lucide-react';
import { Modal } from './Modal';
import type { LegalMeta } from '../platform/types';

interface LegalUpdateModalProps {
  open: boolean;
  meta: LegalMeta | null;
  busy?: boolean;
  onAcknowledge: () => void;
  onSignOut: () => void;
}

export function LegalUpdateModal({
  open,
  meta,
  busy = false,
  onAcknowledge,
  onSignOut,
}: LegalUpdateModalProps) {
  if (!meta) return null;

  return (
    <Modal
      open={open}
      title="Legal & Privacy Policies Updated"
      onClose={() => {}}
      width="min(580px, calc(100vw - 32px))"
      footer={
        <>
          <button type="button" className="btn" disabled={busy} onClick={onSignOut}>
            <LogOut size={14} /> Sign Out
          </button>
          <button type="button" className="btn btn-primary" disabled={busy} onClick={onAcknowledge}>
            <ShieldCheck size={14} /> Acknowledge &amp; Continue
          </button>
        </>
      }
    >
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12, color: 'var(--text-secondary)' }}>
        <FileText size={14} />
        <span>
          Version <strong className="mono">{meta.legalVersion}</strong> · Updated{' '}
          {new Date(meta.updatedAt).toLocaleDateString()}
        </span>
      </div>

      <div
        style={{
          padding: 12,
          borderRadius: 10,
          border: '1px solid var(--border)',
          background: 'var(--bg-subtle)',
          display: 'flex',
          flexDirection: 'column',
          gap: 8,
        }}
      >
        <strong style={{ fontSize: 13 }}>In Simple Words (Non-Binding Summary)</strong>
        <ul style={{ margin: 0, paddingLeft: 18, fontSize: 12.5, color: 'var(--text-secondary)', display: 'flex', flexDirection: 'column', gap: 5 }}>
          {meta.summaryBullets.map((b, i) => (
            <li key={i}>{b}</li>
          ))}
        </ul>
      </div>

      <div style={{ fontSize: 12, color: 'var(--text-secondary)', display: 'flex', gap: 14, flexWrap: 'wrap' }}>
        <a href={meta.urls.privacy} target="_blank" rel="noreferrer" style={{ color: 'var(--accent)', display: 'inline-flex', alignItems: 'center', gap: 4 }}>
          Privacy Policy <ExternalLink size={11} />
        </a>
        <a href={meta.urls.eula} target="_blank" rel="noreferrer" style={{ color: 'var(--accent)', display: 'inline-flex', alignItems: 'center', gap: 4 }}>
          EULA <ExternalLink size={11} />
        </a>
        <a href={meta.urls.tnc} target="_blank" rel="noreferrer" style={{ color: 'var(--accent)', display: 'inline-flex', alignItems: 'center', gap: 4 }}>
          Terms &amp; Conditions <ExternalLink size={11} />
        </a>
      </div>
    </Modal>
  );
}
