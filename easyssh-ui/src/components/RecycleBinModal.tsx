import { RotateCcw, Trash2 } from 'lucide-react';
import { Modal } from './Modal';
import type { RecycleBinItem } from '../platform/types';

interface RecycleBinModalProps {
  open: boolean;
  items: RecycleBinItem[];
  busy?: boolean;
  onClose: () => void;
  onRestore: (item: RecycleBinItem) => void;
  onPurge: (item: RecycleBinItem) => void;
}

export function RecycleBinModal({
  open,
  items,
  busy = false,
  onClose,
  onRestore,
  onPurge,
}: RecycleBinModalProps) {
  return (
    <Modal
      open={open}
      title={`Recycle Bin (${items.length})`}
      onClose={onClose}
      width="min(620px, calc(100vw - 32px))"
      footer={
        <button type="button" className="btn btn-primary" onClick={onClose}>
          Done
        </button>
      }
    >
      <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)' }}>
        Deleted hosts and SSH keys are kept here for <strong>30 days</strong> before automatic permanent
        removal. You can restore them or permanently delete them immediately.
      </p>
      {items.length === 0 ? (
        <div className="empty-state" style={{ padding: '24px 12px' }}>
          <Trash2 size={24} />
          <strong>Recycle Bin is empty</strong>
        </div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8, maxHeight: 380, overflowY: 'auto' }}>
          {items.map((item) => (
            <div
              key={`${item.kind}:${item.id}`}
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 12,
                padding: '10px 12px',
                borderRadius: 10,
                border: '1px solid var(--border)',
                background: 'var(--bg-subtle)',
                flexWrap: 'wrap',
              }}
            >
              <div style={{ minWidth: 0, flex: 1 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  <span className="badge badge-neutral">
                    {item.kind === 'profile' ? 'Host' : 'SSH Key'}
                  </span>
                  <strong>{item.name}</strong>
                  <span className="badge badge-staging">{item.daysRemaining}d left</span>
                </div>
                <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 3 }}>
                  {item.detail} · Deleted {new Date(item.deletedAt).toLocaleString()}
                </div>
              </div>
              <div style={{ display: 'flex', gap: 6 }}>
                <button
                  type="button"
                  className="btn btn-sm btn-primary"
                  disabled={busy}
                  onClick={() => onRestore(item)}
                >
                  <RotateCcw size={13} /> Restore
                </button>
                <button
                  type="button"
                  className="btn btn-sm btn-danger"
                  disabled={busy}
                  onClick={() => onPurge(item)}
                >
                  <Trash2 size={13} /> Delete Permanently
                </button>
              </div>
            </div>
          ))}
        </div>
      )}
    </Modal>
  );
}
