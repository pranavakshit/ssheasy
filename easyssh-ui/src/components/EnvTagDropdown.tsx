import { useEffect, useMemo, useRef, useState } from 'react';
import { ChevronDown, Lock, Plus, Trash2 } from 'lucide-react';
import {
  BUILTIN_ENV_TAGS,
  CUSTOM_TAG_SWATCHES,
  MAX_CUSTOM_ENV_TAGS,
  type CustomEnvTag,
  type CustomTagColor,
  type EnvTag,
} from '../platform/types';
import { EnvBadge } from './EnvBadge';
import { Modal } from './Modal';

interface EnvTagDropdownProps {
  value: EnvTag;
  customTags: CustomEnvTag[];
  hostCounts?: Record<string, number>;
  onChange: (next: EnvTag) => void;
  onAddCustomTag: (name: string, color: CustomTagColor) => Promise<void>;
  onDeleteCustomTag: (name: string) => Promise<void>;
}

const BUILTIN_META: Array<{ id: EnvTag; label: string; desc: string }> = [
  { id: 'none', label: 'NONE', desc: 'Default — badge hidden on host cards' },
  { id: 'dev', label: 'DEV', desc: 'Low risk (reserved green)' },
  { id: 'staging', label: 'STAGING', desc: 'Pre-production (reserved amber)' },
  { id: 'prod', label: 'PROD', desc: 'Typed confirm on destructive actions (reserved red)' },
];

export function EnvTagDropdown({
  value,
  customTags,
  hostCounts = {},
  onChange,
  onAddCustomTag,
  onDeleteCustomTag,
}: EnvTagDropdownProps) {
  const [open, setOpen] = useState(false);
  const [showCreate, setShowCreate] = useState(false);
  const [newName, setNewName] = useState('');
  const [newColor, setNewColor] = useState<CustomTagColor>('aqua');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<CustomEnvTag | null>(null);
  const rootRef = useRef<HTMLDivElement>(null);

  const takenColors = useMemo(() => {
    const map = new Map<CustomTagColor, string>();
    for (const t of customTags) map.set(t.color, t.name);
    return map;
  }, [customTags]);

  const firstFreeColor = useMemo<CustomTagColor | null>(() => {
    for (const s of CUSTOM_TAG_SWATCHES) {
      if (!takenColors.has(s.id)) return s.id;
    }
    return null;
  }, [takenColors]);

  useEffect(() => {
    if (showCreate && firstFreeColor && takenColors.has(newColor)) {
      setNewColor(firstFreeColor);
    }
  }, [showCreate, firstFreeColor, takenColors, newColor]);

  useEffect(() => {
    if (!open) return;
    const onDocClick = (ev: MouseEvent) => {
      if (rootRef.current && !rootRef.current.contains(ev.target as Node)) {
        setOpen(false);
        setShowCreate(false);
      }
    };
    const onKey = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') {
        setOpen(false);
        setShowCreate(false);
      }
    };
    document.addEventListener('mousedown', onDocClick);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDocClick);
      document.removeEventListener('keydown', onKey);
    };
  }, [open]);

  const normalizedValue = (value || 'none').toLowerCase();
  const displayDesc =
    BUILTIN_META.find((b) => b.id === normalizedValue)?.desc ?? 'Custom cloud-synced tag';

  const handleCreate = async () => {
    setError(null);
    const cleaned = newName.trim().replace(/\s+/g, ' ').toLowerCase();
    if (!cleaned || cleaned.length > 24 || !/^[a-z0-9 _-]+$/.test(cleaned)) {
      setError('1–24 chars (letters, numbers, spaces, _, -).');
      return;
    }
    if ((BUILTIN_ENV_TAGS as readonly string[]).includes(cleaned)) {
      setError(`"${cleaned.toUpperCase()}" is reserved.`);
      return;
    }
    if (customTags.some((t) => t.name.toLowerCase() === cleaned)) {
      setError('Tag name already exists.');
      return;
    }
    if (takenColors.has(newColor)) {
      setError('Choose an unused color swatch.');
      return;
    }
    setBusy(true);
    try {
      await onAddCustomTag(cleaned, newColor);
      onChange(cleaned);
      setNewName('');
      setShowCreate(false);
      setOpen(false);
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div ref={rootRef} className="env-dropdown">
      <button
        type="button"
        className="select env-dropdown-trigger"
        aria-haspopup="listbox"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
      >
        <span style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
          <EnvBadge tag={normalizedValue} customTags={customTags} showNone />
          <span style={{ fontSize: 12, color: 'var(--text-secondary)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
            {displayDesc}
          </span>
        </span>
        <ChevronDown size={15} style={{ flexShrink: 0, color: 'var(--text-muted)' }} />
      </button>

      {open && (
        <div className="env-dropdown-menu" role="listbox" aria-label="Environment tags">
          <div className="env-dropdown-group-label">BUILT-IN (LOCKED)</div>
          {BUILTIN_META.map((b) => (
            <button
              key={b.id}
              type="button"
              role="option"
              aria-selected={normalizedValue === b.id}
              className={`env-dropdown-option ${normalizedValue === b.id ? 'active' : ''}`}
              onClick={() => {
                onChange(b.id);
                setOpen(false);
                setShowCreate(false);
              }}
            >
              <span style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
                <EnvBadge tag={b.id} showNone />
                <span style={{ fontSize: 11.5, color: 'var(--text-secondary)' }}>{b.desc}</span>
              </span>
              <Lock size={12} style={{ color: 'var(--text-muted)', flexShrink: 0 }} />
            </button>
          ))}

          <div className="env-dropdown-group-label" style={{ marginTop: 6 }}>
            CUSTOM TAGS ({customTags.length}/{MAX_CUSTOM_ENV_TAGS})
          </div>
          {customTags.length === 0 ? (
            <div style={{ padding: '6px 10px', fontSize: 11.5, color: 'var(--text-muted)' }}>
              No custom tags yet. Each tag gets its own unique reserved color.
            </div>
          ) : (
            customTags.map((t) => (
              <div
                key={t.name}
                className={`env-dropdown-option ${normalizedValue === t.name.toLowerCase() ? 'active' : ''}`}
                style={{ cursor: 'pointer' }}
              >
                <button
                  type="button"
                  style={{ display: 'flex', alignItems: 'center', gap: 8, flex: 1, background: 'none', border: 'none', padding: 0, textAlign: 'left', cursor: 'pointer' }}
                  onClick={() => {
                    onChange(t.name);
                    setOpen(false);
                    setShowCreate(false);
                  }}
                >
                  <EnvBadge tag={t.name} customTags={customTags} />
                  <span style={{ fontSize: 11.5, color: 'var(--text-muted)' }}>
                    {hostCounts[t.name.toLowerCase()] ?? 0} host(s)
                  </span>
                </button>
                <button
                  type="button"
                  className="btn btn-ghost btn-icon"
                  style={{ width: 24, height: 24, padding: 3 }}
                  title={`Delete "${t.name.toUpperCase()}" (moves hosts to NONE)`}
                  aria-label={`Delete custom tag ${t.name}`}
                  onClick={(e) => {
                    e.stopPropagation();
                    setDeleteTarget(t);
                  }}
                >
                  <Trash2 size={12} />
                </button>
              </div>
            ))
          )}

          {customTags.length < MAX_CUSTOM_ENV_TAGS ? (
            !showCreate ? (
              <button
                type="button"
                className="env-dropdown-add-btn"
                onClick={() => {
                  setError(null);
                  if (firstFreeColor) setNewColor(firstFreeColor);
                  setShowCreate(true);
                }}
              >
                <Plus size={13} /> Add Custom Tag ({MAX_CUSTOM_ENV_TAGS - customTags.length} color slots left)
              </button>
            ) : (
              <div className="env-dropdown-creator">
                <input
                  className="input"
                  placeholder="e.g. Lab, Client, Edge"
                  value={newName}
                  maxLength={24}
                  onChange={(e) => setNewName(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') {
                      e.preventDefault();
                      void handleCreate();
                    }
                  }}
                  autoFocus
                />
                <div style={{ fontSize: 11, color: 'var(--text-secondary)' }}>
                  Choose a unique preset swatch (no hex/RGB to preserve built-in contrast):
                </div>
                <div className="env-swatch-grid">
                  {CUSTOM_TAG_SWATCHES.map((sw) => {
                    const owner = takenColors.get(sw.id);
                    const selected = !owner && newColor === sw.id;
                    return (
                      <button
                        key={sw.id}
                        type="button"
                        disabled={Boolean(owner)}
                        className={`env-swatch-btn ${selected ? 'selected' : ''}`}
                        title={owner ? `Used by ${owner.toUpperCase()}` : sw.label}
                        onClick={() => setNewColor(sw.id)}
                      >
                        <span
                          className="env-swatch-dot"
                          style={{ background: sw.dark, opacity: owner ? 0.35 : 1 }}
                        />
                        <span>{owner ? `${sw.label} (${owner.toUpperCase()})` : sw.label}</span>
                        {owner && <Lock size={10} />}
                      </button>
                    );
                  })}
                </div>
                {error && <div style={{ fontSize: 11.5, color: 'var(--danger)' }}>{error}</div>}
                <div style={{ display: 'flex', gap: 6, justifyContent: 'flex-end' }}>
                  <button type="button" className="btn btn-sm" onClick={() => setShowCreate(false)}>
                    Cancel
                  </button>
                  <button type="button" className="btn btn-primary btn-sm" disabled={busy} onClick={() => void handleCreate()}>
                    Save Tag
                  </button>
                </div>
              </div>
            )
          ) : (
            <div style={{ padding: '6px 10px', fontSize: 11.5, color: 'var(--warning)' }}>
              All {MAX_CUSTOM_ENV_TAGS} unique custom colors are in use. Delete a tag to free its color.
            </div>
          )}
        </div>
      )}

      <Modal
        open={Boolean(deleteTarget)}
        title={`Delete Tag "${deleteTarget?.name.toUpperCase()}"?`}
        onClose={() => setDeleteTarget(null)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setDeleteTarget(null)}>Cancel</button>
            <button
              type="button"
              className="btn btn-danger"
              disabled={busy}
              onClick={async () => {
                if (!deleteTarget) return;
                setBusy(true);
                try {
                  await onDeleteCustomTag(deleteTarget.name);
                  if (normalizedValue === deleteTarget.name.toLowerCase()) onChange('none');
                  setDeleteTarget(null);
                } finally {
                  setBusy(false);
                }
              }}
            >
              Delete Tag &amp; Move Hosts to NONE
            </button>
          </>
        }
      >
        <p style={{ margin: 0, fontSize: 13 }}>
          Deleting <strong>{deleteTarget?.name.toUpperCase()}</strong> frees its unique color slot.{' '}
          <strong>{deleteTarget ? (hostCounts[deleteTarget.name.toLowerCase()] ?? 0) : 0}</strong>{' '}
          host(s) will be reassigned to <strong>NONE</strong> — no hosts will be deleted.
        </p>
      </Modal>
    </div>
  );
}
