import { useEffect, useRef, useState } from 'react';
import {
  ClipboardList,
  Columns2,
  Download,
  PlugZap,
  Plus,
  Radio,
  Search,
  Terminal as TerminalIcon,
  X,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { TerminalPane, type TerminalPaneHandle } from '../components/TerminalPane';
import { SftpView } from './SftpView';
import type { ConnectionProfile, CustomEnvTag, TerminalTabSession, ThemeMode } from '../platform/types';
import { getTransport } from '../platform/transport';

interface TerminalViewProps {
  tabs: TerminalTabSession[];
  activeSessionId: string | null;
  profiles: ConnectionProfile[];
  customTags?: CustomEnvTag[];
  themeMode: ThemeMode;
  scrollbackLines: number;
  sftpPollSecs: number;
  onSelectTab: (sessionId: string) => void;
  onCloseTab: (sessionId: string) => void;
  onReconnectTab: (tabId: string) => void;
  onCancelReconnect: (tabId: string) => void;
  onOpenProfile: (profile: ConnectionProfile) => void;
  onOpenClipboardHistory?: () => void;
  onUserActivity?: () => void;
  onRegisterWriter: (tabId: string, fn: ((data: string) => void) | null) => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

export function TerminalView({
  tabs,
  activeSessionId,
  profiles,
  customTags,
  themeMode,
  scrollbackLines,
  sftpPollSecs,
  onSelectTab,
  onCloseTab,
  onReconnectTab,
  onCancelReconnect,
  onOpenProfile,
  onOpenClipboardHistory,
  onUserActivity,
  onRegisterWriter,
  onToast,
}: TerminalViewProps) {
  const transport = getTransport();
  const paneRefs = useRef<Map<string, TerminalPaneHandle | null>>(new Map());
  const [broadcast, setBroadcast] = useState(false);
  const [splitOpen, setSplitOpen] = useState(false);
  const [splitPct, setSplitPct] = useState(65);
  const splitContainerRef = useRef<HTMLDivElement>(null);
  const draggingRef = useRef(false);

  const activeTab = tabs.find((t) => t.sessionId === activeSessionId) ?? tabs[0] ?? null;

  useEffect(() => {
    const onMove = (e: MouseEvent) => {
      if (!draggingRef.current || !splitContainerRef.current) return;
      const r = splitContainerRef.current.getBoundingClientRect();
      const pct = ((e.clientX - r.left) / r.width) * 100;
      setSplitPct(Math.max(30, Math.min(82, pct)));
    };
    const onUp = () => {
      draggingRef.current = false;
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
    return () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
  }, []);

  if (tabs.length === 0) {
    return (
      <div className="page-scroll">
        <div className="empty-state" style={{ marginTop: 40 }}>
          <TerminalIcon size={34} />
          <h1 className="page-title">No Active SSH Terminals</h1>
          <p style={{ maxWidth: 440, margin: 0 }}>
            Open a host from the Hosts tab to start a native <code>xterm-256color</code> PTY session.
          </p>
          {profiles.length > 0 && (
            <div className="chip-row" style={{ justifyContent: 'center', marginTop: 8 }}>
              {profiles.slice(0, 6).map((p) => (
                <button key={p.id} type="button" className="btn btn-primary btn-sm" onClick={() => onOpenProfile(p)}>
                  <Plus size={13} />
                  {p.name}
                </button>
              ))}
            </div>
          )}
        </div>
      </div>
    );
  }

  const handleSaveTranscript = async () => {
    if (!activeTab) return;
    const handle = paneRefs.current.get(activeTab.tabId);
    if (!handle) return;
    const content = handle.getTranscript();
    const fname = `easyssh-${activeTab.profile.name}-${Date.now()}.log`.replace(/\s+/g, '-');
    try {
      const saved = await transport.saveTranscript(fname, content);
      onToast(`Saved redacted transcript: ${saved}`, 'success');
    } catch (err) {
      onToast(String(err), 'error');
    }
  };

  return (
    <div className="terminal-workspace">
      <div className="tab-bar">
        <div className="tab-list" role="tablist">
          {tabs.map((tab) => (
            <div
              key={tab.tabId}
              role="tab"
              aria-selected={tab.sessionId === activeTab?.sessionId}
              className={`term-tab ${tab.sessionId === activeTab?.sessionId ? 'active' : ''}`}
              onClick={() => onSelectTab(tab.sessionId)}
            >
              <span className={`status-dot ${tab.connected ? 'ok' : tab.reconnecting ? 'warn' : 'err'}`} />
              <span className="term-tab-title">{tab.profile.name}</span>
              <EnvBadge tag={tab.profile.envTag} customTags={customTags} />
              {tab.connected && tab.rttMs != null && <span className="mono tab-rtt">{tab.rttMs}ms</span>}
              {!tab.connected && tab.reconnecting && (
                <span className="tab-status-pill reconnecting">
                  {tab.reconnectNextInSecs && tab.reconnectNextInSecs > 0
                    ? `Reconnecting (${tab.reconnectNextInSecs}s)`
                    : 'Reconnecting…'}
                </span>
              )}
              {!tab.connected && !tab.reconnecting && (
                <span className="tab-status-pill disconnected">Disconnected</span>
              )}
              <button
                type="button"
                className="btn btn-ghost btn-icon"
                style={{ width: 20, height: 20, padding: 2 }}
                aria-label={`Close ${tab.profile.name}`}
                onClick={(e) => {
                  e.stopPropagation();
                  onCloseTab(tab.sessionId);
                }}
              >
                <X size={12} />
              </button>
            </div>
          ))}
        </div>
        <div className="tab-actions">
          <button
            type="button"
            className={`btn btn-sm ${broadcast ? 'btn-danger' : ''}`}
            title="Broadcast input to all open tabs"
            onClick={() => setBroadcast((v) => !v)}
          >
            <Radio size={13} />
            {broadcast ? 'Broadcast ON' : 'Broadcast'}
          </button>
          <button
            type="button"
            className={`btn btn-sm ${splitOpen ? 'btn-primary' : ''}`}
            title="Toggle Split View (Terminal + SFTP)"
            onClick={() => setSplitOpen((v) => !v)}
          >
            <Columns2 size={13} />
            Split
          </button>
          {onOpenClipboardHistory && (
            <button
              type="button"
              className="btn btn-ghost btn-icon"
              title="Clipboard History (RAM only)"
              aria-label="Clipboard History"
              onClick={onOpenClipboardHistory}
            >
              <ClipboardList size={14} />
            </button>
          )}
          <button
            type="button"
            className="btn btn-ghost btn-icon"
            title="Search terminal (Ctrl+Shift+F)"
            aria-label="Search terminal"
            onClick={() => activeTab && paneRefs.current.get(activeTab.tabId)?.toggleSearch()}
          >
            <Search size={14} />
          </button>
          <button
            type="button"
            className="btn btn-ghost btn-icon"
            title="Export redacted transcript (local only)"
            aria-label="Export transcript"
            onClick={handleSaveTranscript}
          >
            <Download size={14} />
          </button>
          {activeTab && (
            <button
              type="button"
              className="btn btn-danger btn-sm"
              title="Disconnect this SSH session and sync with cloud"
              onClick={() => onCloseTab(activeTab.sessionId)}
            >
              <PlugZap size={13} />
              Disconnect
            </button>
          )}
        </div>
      </div>

      {broadcast && (
        <div className="broadcast-banner" role="alert">
          <Radio size={15} />
          <span>
            <strong>BROADCAST INPUT ACTIVE —</strong> every keystroke is sent simultaneously to{' '}
            {tabs.filter((t) => t.connected).length} open terminal(s). Disable before typing passwords or destructive
            commands!
          </span>
          <button type="button" className="btn btn-sm" onClick={() => setBroadcast(false)}>
            Disable
          </button>
        </div>
      )}

      <div ref={splitContainerRef} className="terminal-split-area">
        <div className="terminal-stack" style={{ flex: splitOpen ? `0 0 ${splitPct}%` : '1 1 auto' }}>
          {tabs.map((tab) => {
            const isActive = tab.sessionId === activeTab?.sessionId;
            return (
              <div
                key={tab.tabId}
                style={{
                  display: isActive ? 'flex' : 'none',
                  flex: 1,
                  minHeight: 0,
                  flexDirection: 'column',
                }}
              >
                {!tab.connected && (
                  <div
                    className={`alert ${tab.reconnecting ? 'alert-warning' : 'alert-danger'}`}
                    style={{
                      borderRadius: 0,
                      borderLeft: 'none',
                      borderRight: 'none',
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      gap: 12,
                      flexWrap: 'wrap',
                    }}
                  >
                    <span>
                      <strong>{tab.reconnecting ? 'Reconnecting' : 'Disconnected'}</strong>
                      {tab.exitReason ? ` — ${tab.exitReason}` : ''}
                      {tab.reconnecting && tab.reconnectAttempt
                        ? tab.reconnectNextInSecs && tab.reconnectNextInSecs > 0
                          ? ` (attempt ${tab.reconnectAttempt}/6 in ${tab.reconnectNextInSecs}s)`
                          : ` (attempt ${tab.reconnectAttempt}/6…)`
                        : tab.reconnectExhausted
                          ? ' (auto-reconnect stopped after 6 attempts)'
                          : ''}
                    </span>
                    <div style={{ display: 'flex', gap: 6 }}>
                      {tab.reconnecting && (
                        <button
                          type="button"
                          className="btn btn-sm"
                          onClick={() => onCancelReconnect(tab.tabId)}
                        >
                          Cancel
                        </button>
                      )}
                      <button
                        type="button"
                        className="btn btn-primary btn-sm"
                        onClick={() => onReconnectTab(tab.tabId)}
                      >
                        Reconnect Now
                      </button>
                    </div>
                  </div>
                )}
                <TerminalPane
                  ref={(handle) => {
                    paneRefs.current.set(tab.tabId, handle);
                    onRegisterWriter(tab.tabId, handle ? handle.write : null);
                  }}
                  themeMode={themeMode}
                  scrollbackLines={scrollbackLines}
                  active={isActive}
                  onData={(data) => {
                    onUserActivity?.();
                    if (broadcast) {
                      for (const t of tabs) {
                        if (t.connected) transport.terminalWrite(t.sessionId, data).catch(() => {});
                      }
                    } else if (tab.connected) {
                      transport.terminalWrite(tab.sessionId, data).catch(() => {});
                    }
                  }}
                  onResize={(cols, rows) => {
                    if (tab.connected) transport.terminalResize(tab.sessionId, cols, rows).catch(() => {});
                  }}
                />
              </div>
            );
          })}
        </div>

        {splitOpen && (
          <>
            <div
              className="split-divider"
              role="separator"
              aria-orientation="vertical"
              onMouseDown={() => {
                draggingRef.current = true;
              }}
            />
            <div className="split-right-pane">
              <SftpView session={activeTab} pollSecs={sftpPollSecs} compact onToast={onToast} />
            </div>
          </>
        )}
      </div>
    </div>
  );
}
