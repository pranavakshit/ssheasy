import { useCallback, useEffect, useRef, useState } from 'react';
import RFB from '@novnc/novnc';
import {
  Camera,
  ClipboardList,
  Copy,
  Eye,
  KeyRound,
  Maximize2,
  Minimize2,
  PlugZap,
  RefreshCw,
  ShieldOff,
  Wrench,
} from 'lucide-react';
import { EnvBadge } from '../components/EnvBadge';
import { Modal } from '../components/Modal';
import { getTransport } from '../platform/transport';
import type { ConnectionProfile, CustomEnvTag, VncBridgeInfo } from '../platform/types';

export interface VncTabSession {
  tabId: string;
  sshSessionId: string;
  profile: ConnectionProfile;
  tunnelId: string;
  localPort: number;
  remotePort: number;
  bridge: VncBridgeInfo;
  connected: boolean;
}

interface VncViewerViewProps {
  tab: VncTabSession;
  customTags?: CustomEnvTag[];
  clipboardDisabled: boolean;
  onCaptureClipboard: (text: string, source: string) => void;
  onOpenClipboardHistory: () => void;
  onToggleClipboardDisabled: (next: boolean) => void;
  onUserActivity: () => void;
  onStatusChange: (tabId: string, connected: boolean) => void;
  onRerunSetup: (tab: VncTabSession) => void;
  onDisconnect: (tab: VncTabSession) => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

const RECONNECT_DELAYS_SECS = [1, 2, 4, 8, 16, 32] as const;

export function VncViewerView({
  tab,
  customTags,
  clipboardDisabled,
  onCaptureClipboard,
  onOpenClipboardHistory,
  onToggleClipboardDisabled,
  onUserActivity,
  onStatusChange,
  onRerunSetup,
  onDisconnect,
  onToast,
}: VncViewerViewProps) {
  const transport = getTransport();
  const containerRef = useRef<HTMLDivElement>(null);
  const screenRef = useRef<HTMLDivElement>(null);
  const rfbRef = useRef<RFB | null>(null);
  const manualCloseRef = useRef(false);
  const reconnectTimerRef = useRef<{ timeout: number; tick: number } | null>(null);
  const clipboardDisabledRef = useRef(clipboardDisabled);

  const [connected, setConnected] = useState(false);
  const [desktopName, setDesktopName] = useState('');
  const [scaleToFit, setScaleToFit] = useState(true);
  const [viewOnly, setViewOnly] = useState(Boolean(tab.profile.remoteDesktop?.viewOnly));
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [reconnecting, setReconnecting] = useState(false);
  const [reconnectAttempt, setReconnectAttempt] = useState(0);
  const [reconnectNextSecs, setReconnectNextSecs] = useState(0);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const [credsOpen, setCredsOpen] = useState(false);
  const [credUser, setCredUser] = useState(tab.profile.username);
  const [credPass, setCredPass] = useState('');
  const [credNeedsUser, setCredNeedsUser] = useState(false);

  useEffect(() => {
    clipboardDisabledRef.current = clipboardDisabled;
  }, [clipboardDisabled]);

  const clearReconnect = useCallback(() => {
    if (reconnectTimerRef.current) {
      window.clearTimeout(reconnectTimerRef.current.timeout);
      window.clearInterval(reconnectTimerRef.current.tick);
      reconnectTimerRef.current = null;
    }
  }, []);

  const connectRfb = useCallback(
    async (attemptIdx = 0, reuseCurrentBridge = true) => {
      if (!screenRef.current || manualCloseRef.current) return;
      clearReconnect();
      setErrorMsg(null);
      if (rfbRef.current) {
        try {
          rfbRef.current.disconnect();
        } catch {}
        rfbRef.current = null;
      }
      screenRef.current.innerHTML = '';

      let bridge = tab.bridge;
      if (!reuseCurrentBridge) {
        try {
          bridge = await transport.vncStartBridge(tab.localPort);
        } catch (err) {
          setErrorMsg(err instanceof Error ? err.message : String(err));
          return;
        }
      }

      const sep = bridge.wsUrl.includes('?') ? '&' : '?';
      const url = `${bridge.wsUrl}${sep}token=${encodeURIComponent(bridge.token)}`;
      const rfb = new RFB(screenRef.current, url, {
        wsProtocols: ['binary'],
        shared: true,
      });
      rfb.scaleViewport = scaleToFit;
      rfb.resizeSession = tab.profile.remoteDesktop?.dynamicResize ?? true;
      rfb.viewOnly = viewOnly;
      rfb.background = '#0d1117';
      rfb.showDotCursor = true;
      const quality = tab.profile.remoteDesktop?.quality ?? 'balanced';
      rfb.qualityLevel = quality === 'best' ? 9 : quality === 'low' ? 3 : 6;
      rfb.compressionLevel = quality === 'best' ? 1 : quality === 'low' ? 8 : 3;

      rfb.addEventListener('connect', () => {
        setConnected(true);
        setReconnecting(false);
        setReconnectAttempt(0);
        setReconnectNextSecs(0);
        setErrorMsg(null);
        onStatusChange(tab.tabId, true);
      });

      rfb.addEventListener('desktopname', (ev) => {
        setDesktopName(ev.detail.name || '');
      });

      rfb.addEventListener('credentialsrequired', (ev) => {
        const types = ev.detail.types ?? [];
        setCredNeedsUser(types.includes('username'));
        setCredsOpen(true);
      });

      rfb.addEventListener('securityfailure', (ev) => {
        setErrorMsg(ev.detail.reason || `VNC authentication rejected (status ${ev.detail.status}).`);
        manualCloseRef.current = true;
      });

      rfb.addEventListener('clipboard', (ev) => {
        if (clipboardDisabledRef.current) return;
        const text = ev.detail.text ?? '';
        if (!text) return;
        onCaptureClipboard(text, `${tab.profile.name} (VNC)`);
        navigator.clipboard?.writeText(text).catch(() => {});
      });

      rfb.addEventListener('disconnect', (ev) => {
        setConnected(false);
        onStatusChange(tab.tabId, false);
        if (manualCloseRef.current || ev.detail.clean) return;
        if (attemptIdx >= RECONNECT_DELAYS_SECS.length) {
          setReconnecting(false);
          setErrorMsg('Auto-reconnect stopped after 6 attempts.');
          return;
        }
        const delay = RECONNECT_DELAYS_SECS[attemptIdx];
        let rem: number = delay;
        setReconnecting(true);
        setReconnectAttempt(attemptIdx + 1);
        setReconnectNextSecs(rem);
        const tick = window.setInterval(() => {
          rem = Math.max(0, rem - 1);
          setReconnectNextSecs(rem);
        }, 1000);
        const timeout = window.setTimeout(() => {
          void connectRfb(attemptIdx + 1, false);
        }, delay * 1000);
        reconnectTimerRef.current = { timeout, tick };
      });

      rfbRef.current = rfb;
    },
    [
      clearReconnect,
      onCaptureClipboard,
      onStatusChange,
      scaleToFit,
      tab,
      transport,
      viewOnly,
    ],
  );

  useEffect(() => {
    manualCloseRef.current = false;
    void connectRfb(0, true);
    return () => {
      manualCloseRef.current = true;
      clearReconnect();
      try {
        rfbRef.current?.disconnect();
      } catch {}
      rfbRef.current = null;
    };
  }, [tab.tabId]);

  useEffect(() => {
    if (rfbRef.current) rfbRef.current.scaleViewport = scaleToFit;
  }, [scaleToFit]);

  useEffect(() => {
    if (rfbRef.current) rfbRef.current.viewOnly = viewOnly;
  }, [viewOnly]);

  useEffect(() => {
    const onFs = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', onFs);
    return () => document.removeEventListener('fullscreenchange', onFs);
  }, []);

  const sendPaste = async () => {
    if (clipboardDisabled) {
      onToast('Clipboard sync kill-switch is ON.', 'info');
      return;
    }
    try {
      const text = await navigator.clipboard.readText();
      if (!text) return;
      rfbRef.current?.clipboardPasteFrom(text);
      onCaptureClipboard(text, 'Local → VNC');
      onToast('Sent clipboard text to remote desktop.', 'success');
    } catch {
      onToast('Could not read local clipboard.', 'error');
    }
  };

  const takeScreenshot = () => {
    if (!rfbRef.current) return;
    try {
      const url = rfbRef.current.toDataURL('image/png');
      const a = document.createElement('a');
      a.href = url;
      a.download = `easyssh-vnc-${tab.profile.name.replace(/\s+/g, '-')}-${Date.now()}.png`;
      a.click();
      onToast('Saved VNC screenshot.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    }
  };

  const tunnelCmd = `ssh -N -L 127.0.0.1:${tab.localPort}:127.0.0.1:${tab.remotePort} ${tab.profile.username}@${tab.profile.host} -p ${tab.profile.port}`;

  return (
    <div
      ref={containerRef}
      className="terminal-workspace"
      onMouseMove={() => onUserActivity()}
      onKeyDown={() => onUserActivity()}
      onWheel={() => onUserActivity()}
    >
      <div className="tab-bar" style={{ flexWrap: 'wrap' }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
          <span className={`status-dot ${connected ? 'ok' : reconnecting ? 'warn' : 'err'}`} />
          <strong style={{ fontSize: 13 }}>{desktopName || tab.profile.name}</strong>
          <EnvBadge tag={tab.profile.envTag} customTags={customTags} />
          <span className={`tab-status-pill ${connected ? '' : reconnecting ? 'reconnecting' : 'disconnected'}`}>
            {connected
              ? `LIVE :${tab.localPort}`
              : reconnecting
                ? reconnectNextSecs > 0
                  ? `Reconnecting (${reconnectNextSecs}s)`
                  : `Reconnecting (${reconnectAttempt}/6)…`
                : 'Disconnected'}
          </span>
        </div>

        <div className="tab-actions" style={{ flexWrap: 'wrap' }}>
          <button
            type="button"
            className={`btn btn-sm ${scaleToFit ? 'btn-primary' : ''}`}
            onClick={() => setScaleToFit((v) => !v)}
          >
            {scaleToFit ? 'Fit' : '100%'}
          </button>
          <button
            type="button"
            className={`btn btn-sm ${viewOnly ? 'btn-warning' : ''}`}
            onClick={() => setViewOnly((v) => !v)}
          >
            <Eye size={13} /> {viewOnly ? 'View-Only' : 'Interactive'}
          </button>
          <button
            type="button"
            className={`btn btn-sm ${clipboardDisabled ? 'btn-danger' : ''}`}
            title="Pause/resume clipboard sync"
            onClick={() => onToggleClipboardDisabled(!clipboardDisabled)}
          >
            <ShieldOff size={13} /> {clipboardDisabled ? 'Clip OFF' : 'Clip ON'}
          </button>
          <button type="button" className="btn btn-sm" onClick={sendPaste} disabled={!connected || clipboardDisabled}>
            Paste
          </button>
          <button type="button" className="btn btn-sm" title="Clipboard History" onClick={onOpenClipboardHistory}>
            <ClipboardList size={13} />
          </button>
          <button
            type="button"
            className="btn btn-sm"
            disabled={!connected || viewOnly}
            onClick={() => rfbRef.current?.sendCtrlAltDel()}
          >
            Ctrl+Alt+Del
          </button>
          <button
            type="button"
            className="btn btn-sm"
            disabled={!connected || viewOnly}
            title="Send Meta / Command / Windows key"
            onClick={() => rfbRef.current?.sendKey(0xffeb, 'MetaLeft')}
          >
            <KeyRound size={13} /> Cmd
          </button>
          <button type="button" className="btn btn-sm" title="Save PNG screenshot" onClick={takeScreenshot} disabled={!connected}>
            <Camera size={13} />
          </button>
          <button
            type="button"
            className="btn btn-sm"
            title="Copy SSH tunnel command"
            onClick={() => navigator.clipboard.writeText(tunnelCmd).then(() => onToast('Copied tunnel command.', 'success'))}
          >
            <Copy size={13} />
          </button>
          <button type="button" className="btn btn-sm" title="Re-run target Remote Desktop setup" onClick={() => onRerunSetup(tab)}>
            <Wrench size={13} />
          </button>
          <button
            type="button"
            className="btn btn-sm"
            title="Toggle fullscreen"
            onClick={() => {
              if (document.fullscreenElement) void document.exitFullscreen();
              else void containerRef.current?.requestFullscreen?.();
            }}
          >
            {isFullscreen ? <Minimize2 size={13} /> : <Maximize2 size={13} />}
          </button>
          <button
            type="button"
            className="btn btn-danger btn-sm"
            onClick={() => {
              manualCloseRef.current = true;
              clearReconnect();
              onDisconnect(tab);
            }}
          >
            <PlugZap size={13} /> Disconnect
          </button>
        </div>
      </div>

      {errorMsg && (
        <div className="alert alert-danger" style={{ borderRadius: 0, justifyContent: 'space-between', alignItems: 'center' }}>
          <span>{errorMsg}</span>
          <button
            type="button"
            className="btn btn-primary btn-sm"
            onClick={() => {
              manualCloseRef.current = false;
              void connectRfb(0, false);
            }}
          >
            <RefreshCw size={13} /> Reconnect Now
          </button>
        </div>
      )}

      <div
        ref={screenRef}
        style={{
          flex: 1,
          minHeight: 0,
          background: '#0d1117',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          overflow: 'auto',
        }}
      />

      <Modal
        open={credsOpen}
        title={`VNC Authentication — ${tab.profile.name}`}
        onClose={() => {
          setCredsOpen(false);
          manualCloseRef.current = true;
          onDisconnect(tab);
        }}
        footer={
          <>
            <button
              type="button"
              className="btn"
              onClick={() => {
                setCredsOpen(false);
                manualCloseRef.current = true;
                onDisconnect(tab);
              }}
            >
              Cancel
            </button>
            <button
              type="submit"
              form="vnc-cred-form"
              className="btn btn-primary"
            >
              Connect
            </button>
          </>
        }
      >
        <form
          id="vnc-cred-form"
          style={{ display: 'flex', flexDirection: 'column', gap: 10 }}
          onSubmit={(e) => {
            e.preventDefault();
            rfbRef.current?.sendCredentials({
              ...(credNeedsUser ? { username: credUser } : {}),
              password: credPass,
            });
            setCredPass('');
            setCredsOpen(false);
          }}
        >
          {credNeedsUser && (
            <div className="field">
              <label htmlFor="vnc-u">Username</label>
              <input
                id="vnc-u"
                className="input mono"
                value={credUser}
                onChange={(e) => setCredUser(e.target.value)}
                required
              />
            </div>
          )}
          <div className="field">
            <label htmlFor="vnc-p">VNC Password</label>
            <input
              id="vnc-p"
              type="password"
              className="input"
              value={credPass}
              onChange={(e) => setCredPass(e.target.value)}
              autoFocus
              required
            />
          </div>
        </form>
      </Modal>
    </div>
  );
}
