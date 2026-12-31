import { ClipboardList, Copy, ShieldOff, Trash2, X } from 'lucide-react';
import { Modal } from './Modal';

export interface ClipboardHistoryEntry {
  id: number;
  text: string;
  source: string;
  createdAt: number;
}

interface ClipboardHistoryDrawerProps {
  open: boolean;
  entries: ClipboardHistoryEntry[];
  disabled: boolean;
  clearSecs: number;
  onToggleDisabled: (next: boolean) => void;
  onCopy: (entry: ClipboardHistoryEntry) => void;
  onRemove: (id: number) => void;
  onClearAll: () => void;
  onClose: () => void;
}

export function ClipboardHistoryDrawer({
  open,
  entries,
  disabled,
  clearSecs,
  onToggleDisabled,
  onCopy,
  onRemove,
  onClearAll,
  onClose,
}: ClipboardHistoryDrawerProps) {
  return (
    <Modal
      open={open}
      title={`Clipboard History (${entries.length}/10)`}
      onClose={onClose}
      width="min(540px, calc(100vw - 32px))"
      footer={
        <>
          <button
            type="button"
            className="btn btn-danger btn-sm"
            disabled={entries.length === 0}
            onClick={onClearAll}
          >
            <Trash2 size={13} /> Clear All
          </button>
          <button type="button" className="btn btn-primary btn-sm" onClick={onClose}>
            Done
          </button>
        </>
      }
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
        <span style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
          Stored strictly in RAM (max 10 items, cleared on exit).
          {clearSecs > 0 ? ` Copied items auto-clear after ${clearSecs}s.` : ''}
        </span>
        <label className="checkbox-row" style={{ fontSize: 12 }}>
          <input
            type="checkbox"
            checked={disabled}
            onChange={(e) => onToggleDisabled(e.target.checked)}
          />
          <ShieldOff size={13} /> Kill-switch (pause sync)
        </label>
      </div>

      {disabled && (
        <div className="alert alert-warning">
          <span>Remote clipboard sync is paused. Incoming and outgoing clipboard traffic is blocked.</span>
        </div>
      )}

      {entries.length === 0 ? (
        <div className="empty-state" style={{ padding: '24px 12px' }}>
          <ClipboardList size={24} />
          <strong>No clipboard items captured in this session</strong>
        </div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8, maxHeight: 360, overflowY: 'auto' }}>
          {entries.map((entry) => (
            <div
              key={entry.id}
              style={{
                display: 'flex',
                alignItems: 'flex-start',
                justifyContent: 'space-between',
                gap: 10,
                padding: '9px 11px',
                borderRadius: 8,
                border: '1px solid var(--border)',
                background: 'var(--bg-subtle)',
              }}
            >
              <div style={{ minWidth: 0, flex: 1 }}>
                <div
                  className="mono"
                  style={{
                    fontSize: 12,
                    whiteSpace: 'pre-wrap',
                    wordBreak: 'break-word',
                    maxHeight: 84,
                    overflow: 'hidden',
                  }}
                >
                  {entry.text}
                </div>
                <div style={{ fontSize: 11, color: 'var(--text-muted)', marginTop: 4 }}>
                  {entry.source} · {new Date(entry.createdAt).toLocaleTimeString()}
                </div>
              </div>
              <div style={{ display: 'flex', gap: 4, flexShrink: 0 }}>
                <button
                  type="button"
                  className="btn btn-sm"
                  disabled={disabled}
                  title="Copy to clipboard"
                  onClick={() => onCopy(entry)}
                >
                  <Copy size={13} />
                </button>
                <button
                  type="button"
                  className="btn btn-ghost btn-icon"
                  aria-label="Remove item"
                  onClick={() => onRemove(entry.id)}
                >
                  <X size={13} />
                </button>
              </div>
            </div>
          ))}
        </div>
      )}
    </Modal>
  );
}
