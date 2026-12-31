import { useEffect, useMemo, useState } from 'react';
import { MonitorUp, Search, Server, Terminal } from 'lucide-react';
import { EnvBadge } from './EnvBadge';
import { Modal } from './Modal';
import type { ConnectionProfile, CustomEnvTag, TerminalTabSession } from '../platform/types';

export interface QuickVncTab {
  tabId: string;
  title: string;
  host: string;
  port: number;
  connected: boolean;
}

interface QuickSwitcherModalProps {
  open: boolean;
  profiles: ConnectionProfile[];
  tabs: TerminalTabSession[];
  vncTabs: QuickVncTab[];
  customTags?: CustomEnvTag[];
  onClose: () => void;
  onSelectProfile: (p: ConnectionProfile) => void;
  onSelectTab: (sessionId: string) => void;
  onSelectVncTab: (tabId: string) => void;
}

interface QuickItem {
  key: string;
  kind: 'tab' | 'vnc' | 'host';
  title: string;
  subtitle: string;
  envTag?: string;
  action: () => void;
}

export function QuickSwitcherModal({
  open,
  profiles,
  tabs,
  vncTabs,
  customTags,
  onClose,
  onSelectProfile,
  onSelectTab,
  onSelectVncTab,
}: QuickSwitcherModalProps) {
  const [query, setQuery] = useState('');
  const [idx, setIdx] = useState(0);

  useEffect(() => {
    if (open) {
      setQuery('');
      setIdx(0);
    }
  }, [open]);

  const items = useMemo<QuickItem[]>(() => {
    const q = query.trim().toLowerCase();
    const list: QuickItem[] = [];
    for (const t of tabs) {
      list.push({
        key: `tab:${t.tabId}`,
        kind: 'tab',
        title: t.profile.name,
        subtitle: `Open SSH · ${t.profile.username}@${t.profile.host}:${t.profile.port}${t.connected ? ' (Live)' : ' (Offline)'}`,
        envTag: t.profile.envTag,
        action: () => onSelectTab(t.sessionId),
      });
    }
    for (const v of vncTabs) {
      list.push({
        key: `vnc:${v.tabId}`,
        kind: 'vnc',
        title: v.title,
        subtitle: `VNC Remote Desktop · ${v.host}:${v.port}${v.connected ? ' (Live)' : ' (Disconnected)'}`,
        action: () => onSelectVncTab(v.tabId),
      });
    }
    for (const p of profiles) {
      list.push({
        key: `host:${p.id}`,
        kind: 'host',
        title: p.name,
        subtitle: `Connect · ${p.username}@${p.host}:${p.port}${p.group ? ` · ${p.group}` : ''}`,
        envTag: p.envTag,
        action: () => onSelectProfile(p),
      });
    }
    if (!q) return list;
    return list.filter(
      (item) =>
        item.title.toLowerCase().includes(q) ||
        item.subtitle.toLowerCase().includes(q) ||
        (item.envTag && item.envTag.toLowerCase().includes(q)),
    );
  }, [profiles, tabs, vncTabs, query, onSelectProfile, onSelectTab, onSelectVncTab]);

  useEffect(() => {
    setIdx((prev) => Math.min(prev, Math.max(0, items.length - 1)));
  }, [items.length]);

  const runSelected = (targetIdx: number) => {
    const item = items[targetIdx];
    if (!item) return;
    onClose();
    item.action();
  };

  return (
    <Modal
      open={open}
      title="Quick Switcher (Ctrl+K)"
      onClose={onClose}
      width="min(560px, calc(100vw - 32px))"
    >
      <div className="search-wrap" style={{ maxWidth: 'none' }}>
        <Search size={15} />
        <input
          type="search"
          className="input"
          autoFocus
          placeholder="Jump to host, open SSH tab, or VNC session..."
          value={query}
          onChange={(e) => {
            setQuery(e.target.value);
            setIdx(0);
          }}
          onKeyDown={(e) => {
            if (e.key === 'ArrowDown') {
              e.preventDefault();
              setIdx((v) => Math.min(items.length - 1, v + 1));
            } else if (e.key === 'ArrowUp') {
              e.preventDefault();
              setIdx((v) => Math.max(0, v - 1));
            } else if (e.key === 'Enter' && items.length > 0) {
              e.preventDefault();
              runSelected(idx);
            }
          }}
        />
      </div>

      {items.length === 0 ? (
        <div className="empty-state" style={{ padding: '24px 12px' }}>
          <span>No matching hosts or active tabs.</span>
        </div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 4, maxHeight: 340, overflowY: 'auto' }}>
          {items.map((item, i) => (
            <button
              key={item.key}
              type="button"
              className={`quick-switcher-row ${i === idx ? 'active' : ''}`}
              onMouseEnter={() => setIdx(i)}
              onClick={() => runSelected(i)}
            >
              <span style={{ color: 'var(--accent)', display: 'inline-flex', flexShrink: 0 }}>
                {item.kind === 'tab' ? (
                  <Terminal size={15} />
                ) : item.kind === 'vnc' ? (
                  <MonitorUp size={15} />
                ) : (
                  <Server size={15} />
                )}
              </span>
              <span style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-start', minWidth: 0, flex: 1 }}>
                <span style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 600 }}>
                  <span>{item.title}</span>
                  {item.envTag && <EnvBadge tag={item.envTag} customTags={customTags} />}
                </span>
                <span className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', maxWidth: '100%' }}>
                  {item.subtitle}
                </span>
              </span>
            </button>
          ))}
        </div>
      )}
    </Modal>
  );
}
