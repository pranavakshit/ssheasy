import { useCallback, useEffect, useMemo, useState } from 'react';
import { AlertTriangle, FileText, RefreshCw } from 'lucide-react';
import { Modal } from './Modal';
import { SkeletonBox, SkeletonRegion } from './Skeleton';

export type LegalDocPath = '/privacy' | '/eula' | '/tnc' | '/account/delete';

export const LEGAL_DOC_TABS: Array<{ path: LegalDocPath; label: string; title: string }> = [
  { path: '/privacy', label: 'Privacy Policy', title: 'Privacy Policy' },
  { path: '/eula', label: 'EULA', title: 'End-User License Agreement (EULA)' },
  { path: '/tnc', label: 'Terms', title: 'Terms & Conditions' },
  { path: '/account/delete', label: 'Deletion Info', title: 'Account & Data Deletion' },
];

const ALLOWED_LEGAL_HOSTS = new Set(['easyssh.pranavakshit.in', 'api.pranavakshit.in']);

export function resolveLegalDocPath(rawUrlOrPath: string): LegalDocPath {
  const s = rawUrlOrPath.toLowerCase();
  if (s.includes('/account/delete')) return '/account/delete';
  if (s.includes('/eula')) return '/eula';
  if (s.includes('/tnc') || s.includes('/terms')) return '/tnc';
  return '/privacy';
}

function buildSafeDocUrl(baseUrl: string, path: LegalDocPath): string {
  const clean = baseUrl.trim().replace(/\/+$/, '');
  try {
    const parsed = new URL(clean.startsWith('http') ? clean : `https://${clean}`);
    if (parsed.protocol === 'https:' && ALLOWED_LEGAL_HOSTS.has(parsed.hostname.toLowerCase())) {
      return `${parsed.origin}${parsed.pathname.replace(/\/+$/, '')}${path}`;
    }
  } catch {
    // fall through to canonical default
  }
  return `https://api.pranavakshit.in/easyssh${path}`;
}

function sanitizeLegalHtml(rawHtml: string, isDark: boolean): string {
  const parser = new DOMParser();
  const doc = parser.parseFromString(rawHtml, 'text/html');

  // Remove executable / active elements defensively (iframe sandbox="" also blocks execution).
  doc.querySelectorAll('script, iframe, frame, object, embed, form, input, button, link, meta[http-equiv]').forEach((el) => el.remove());

  // Remove top navigation links inside the fetched page — our modal renders interactive tabs above it.
  doc.querySelectorAll('main > nav').forEach((el) => el.remove());

  // Strip inline event handlers and unsafe href protocols.
  doc.querySelectorAll('*').forEach((el) => {
    for (const attr of [...el.attributes]) {
      const name = attr.name.toLowerCase();
      if (name.startsWith('on')) {
        el.removeAttribute(attr.name);
      } else if ((name === 'href' || name === 'src') && /^\s*(javascript|data|vbscript):/i.test(attr.value)) {
        el.removeAttribute(attr.name);
      }
    }
  });

  // Match EasySSH's active light/dark theme inside the isolated frame.
  let schemeMeta = doc.querySelector('meta[name="color-scheme"]');
  if (!schemeMeta) {
    schemeMeta = doc.createElement('meta');
    schemeMeta.setAttribute('name', 'color-scheme');
    doc.head.appendChild(schemeMeta);
  }
  schemeMeta.setAttribute('content', isDark ? 'dark' : 'light');

  const themeStyle = doc.createElement('style');
  themeStyle.textContent = isDark
    ? 'html, body { background: #0d1117 !important; color: #e6edf3 !important; } main { background: #161b22 !important; border-color: #30363d !important; padding: 20px 24px !important; } body { padding: 14px !important; } code { background: #21262d !important; color: #e6edf3 !important; }'
    : 'html, body { background: #f6f8fa !important; color: #1f2328 !important; } main { background: #ffffff !important; border-color: #d0d7de !important; padding: 20px 24px !important; } body { padding: 14px !important; } code { background: #eaeef2 !important; color: #1f2328 !important; }';
  doc.head.appendChild(themeStyle);

  return `<!doctype html>\n${doc.documentElement.outerHTML}`;
}

interface LegalDocModalProps {
  open: boolean;
  initialPath: LegalDocPath;
  apiBase: string;
  onClose: () => void;
}

export function LegalDocModal({
  open,
  initialPath,
  apiBase,
  onClose,
}: LegalDocModalProps) {
  const [activePath, setActivePath] = useState<LegalDocPath>(initialPath);
  const [srcDoc, setSrcDoc] = useState<string>('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (open) setActivePath(initialPath);
  }, [open, initialPath]);

  const activeUrl = useMemo(() => buildSafeDocUrl(apiBase, activePath), [apiBase, activePath]);
  const activeMeta = LEGAL_DOC_TABS.find((t) => t.path === activePath) ?? LEGAL_DOC_TABS[0];

  const isDark =
    typeof document !== 'undefined' &&
    (document.documentElement.getAttribute('data-theme') === 'dark' ||
      (document.documentElement.getAttribute('data-theme') !== 'light' &&
        window.matchMedia?.('(prefers-color-scheme: dark)').matches));

  const fetchDoc = useCallback(async () => {
    setLoading(true);
    setError(null);
    setSrcDoc('');
    const candidates = [activeUrl];
    const fallbackUrl = `https://easyssh.pranavakshit.in${activePath}`;
    if (!candidates.includes(fallbackUrl)) candidates.push(fallbackUrl);

    let lastErr = 'Unable to load legal document.';
    for (const url of candidates) {
      try {
        const resp = await fetch(url, { credentials: 'omit' });
        if (!resp.ok) throw new Error(`Server returned HTTP ${resp.status}`);
        const html = await resp.text();
        setSrcDoc(sanitizeLegalHtml(html, isDark));
        setLoading(false);
        return;
      } catch (err) {
        lastErr = err instanceof Error ? err.message : String(err);
      }
    }
    setError(lastErr);
    setLoading(false);
  }, [activePath, activeUrl, isDark]);

  useEffect(() => {
    if (!open) return;
    void fetchDoc();
  }, [open, fetchDoc]);

  return (
    <Modal
      open={open}
      title={activeMeta.title}
      onClose={onClose}
      width="min(880px, calc(100vw - 40px))"
      footer={
        <>
          <span className="mono" style={{ fontSize: 11, color: 'var(--text-muted)', marginRight: 'auto', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
            {activeUrl}
          </span>
          <button type="button" className="btn btn-sm" disabled={loading} onClick={() => void fetchDoc()}>
            <RefreshCw size={13} className={loading ? 'spin' : undefined} /> Refresh
          </button>
          <button type="button" className="btn btn-primary btn-sm" onClick={onClose}>
            Close
          </button>
        </>
      }
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
        <div className="segmented" role="tablist" aria-label="Legal documents">
          {LEGAL_DOC_TABS.map((tab) => (
            <button
              key={tab.path}
              type="button"
              role="tab"
              aria-selected={activePath === tab.path}
              className={activePath === tab.path ? 'active' : ''}
              onClick={() => setActivePath(tab.path)}
            >
              {tab.label}
            </button>
          ))}
        </div>
        <span style={{ fontSize: 11.5, color: 'var(--text-secondary)', display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <FileText size={13} /> Rendered securely from live URL (scripts disabled)
        </span>
      </div>

      <div
        style={{
          height: 'min(64vh, 560px)',
          borderRadius: 10,
          border: '1px solid var(--border)',
          overflow: 'hidden',
          background: 'var(--bg-canvas)',
          position: 'relative',
        }}
      >
        {loading ? (
          <SkeletonRegion label="Loading legal document" busy>
            <div style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 12 }}>
              <SkeletonBox width="42%" height={24} />
              <SkeletonBox width="92%" height={13} />
              <SkeletonBox width="88%" height={13} />
              <SkeletonBox width="76%" height={13} />
              <SkeletonBox width="36%" height={18} />
              <SkeletonBox width="95%" height={13} />
              <SkeletonBox width="84%" height={13} />
            </div>
          </SkeletonRegion>
        ) : error ? (
          <div style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 12, alignItems: 'flex-start' }}>
            <div className="alert alert-danger" style={{ width: '100%' }}>
              <AlertTriangle size={16} />
              <span>Could not load {activeMeta.title}: {error}</span>
            </div>
            <button type="button" className="btn btn-primary btn-sm" onClick={() => void fetchDoc()}>
              <RefreshCw size={13} /> Retry
            </button>
          </div>
        ) : (
          <iframe
            title={activeMeta.title}
            sandbox=""
            srcDoc={srcDoc}
            style={{ width: '100%', height: '100%', border: 'none', display: 'block' }}
          />
        )}
      </div>
    </Modal>
  );
}
