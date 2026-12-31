import { Archive, RotateCcw, Trash2 } from 'lucide-react';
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
  const recycleItems = items.filter((i) => (i.stage ?? 'recycle_bin') === 'recycle_bin');
  const archiveItems = items.filter((i) => i.stage === 'archive');

  const renderRow = (item: RecycleBinItem, isArchive: boolean) => (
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
          <span className={`badge ${isArchive ? 'badge-prod' : 'badge-staging'}`}>
            {isArchive ? `Archive · ${item.daysRemaining}d till wipe` : `${item.daysRemaining}d in bin`}
          </span>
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
          <Trash2 size={13} /> {isArchive ? 'Permanent Wipe' : 'Delete Permanently'}
        </button>
      </div>
    </div>
  );

  return (
    <Modal
      open={open}
      title={`Recycle Bin & Archive (${items.length})`}
      onClose={onClose}
      width="min(650px, calc(100vw - 32px))"
      footer={
        <button type="button" className="btn btn-primary" onClick={onClose}>
          Done
        </button>
      }
    >
      <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)' }}>
        Deleted hosts and SSH keys stay in the <strong>Recycle Bin for Days 0–30</strong>, then move to the{' '}
        <strong>Extended Archive for Days 31–180</strong> where they can still be restored or wiped immediately.
        On <strong>Day 181</strong>, archived items are permanently purged automatically.
      </p>
      {items.length === 0 ? (
        <div className="empty-state" style={{ padding: '24px 12px' }}>
          <Trash2 size={24} />
          <strong>Recycle Bin &amp; Extended Archive are empty</strong>
        </div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14, maxHeight: 420, overflowY: 'auto' }}>
          {recycleItems.length > 0 && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, fontWeight: 700, color: 'var(--text-secondary)' }}>
                <Trash2 size={13} />
                <span>RECYCLE BIN — Days 0–30 ({recycleItems.length})</span>
              </div>
              {recycleItems.map((item) => renderRow(item, false))}
            </div>
          )}
          {archiveItems.length > 0 && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, fontWeight: 700, color: 'var(--warning)' }}>
                <Archive size={13} />
                <span>EXTENDED ARCHIVE — Days 31–180 ({archiveItems.length})</span>
              </div>
              {archiveItems.map((item) => renderRow(item, true))}
            </div>
          )}
        </div>
      )}
    </Modal>
  );
}
