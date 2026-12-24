import { useEffect, useImperativeHandle, useRef, useState, forwardRef } from 'react';
import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import { SearchAddon } from '@xterm/addon-search';
import { WebLinksAddon } from '@xterm/addon-web-links';
import '@xterm/xterm/css/xterm.css';
import { ChevronDown, ChevronUp, X } from 'lucide-react';
import { resolveEffectiveTheme } from '../platform/theme';
import type { ThemeMode } from '../platform/types';

const DARK_THEME = {
  background: '#0d1117',
  foreground: '#e6edf3',
  cursor: '#2f81f7',
  selectionBackground: 'rgba(47, 129, 247, 0.35)',
  black: '#484f58',
  red: '#ff7b72',
  green: '#3fb950',
  yellow: '#d29922',
  blue: '#58a6ff',
  magenta: '#bc8cff',
  cyan: '#39c5cf',
  white: '#b1bac4',
  brightBlack: '#6e7681',
  brightRed: '#ffa198',
  brightGreen: '#56d364',
  brightYellow: '#e3b341',
  brightBlue: '#79c0ff',
  brightMagenta: '#d2a8ff',
  brightCyan: '#56d4dd',
  brightWhite: '#f0f6fc',
};

const LIGHT_THEME = {
  background: '#ffffff',
  foreground: '#1f2328',
  cursor: '#0969da',
  selectionBackground: 'rgba(9, 105, 218, 0.25)',
  black: '#24292f',
  red: '#cf222e',
  green: '#116329',
  yellow: '#4d2d00',
  blue: '#0969da',
  magenta: '#8250df',
  cyan: '#1b7c83',
  white: '#6e7781',
  brightBlack: '#57606a',
  brightRed: '#a40e26',
  brightGreen: '#1a7f37',
  brightYellow: '#633c01',
  brightBlue: '#218bff',
  brightMagenta: '#a475f9',
  brightCyan: '#3192aa',
  brightWhite: '#8c959f',
};

export interface TerminalPaneHandle {
  write: (data: string) => void;
  focus: () => void;
  getTranscript: () => string;
  toggleSearch: () => void;
  getSize: () => { cols: number; rows: number };
}

interface TerminalPaneProps {
  themeMode: ThemeMode;
  scrollbackLines: number;
  active: boolean;
  onData: (data: string) => void;
  onResize: (cols: number, rows: number) => void;
}

export function redactTranscript(raw: string): string {
  return raw
    .replace(/(password|passwd|pwd|secret|token|api[_-]?key)\s*[:=]\s*\S+/gi, '$1=[REDACTED]')
    .replace(/Bearer\s+[A-Za-z0-9._\-]+/gi, 'Bearer [REDACTED]')
    .replace(/AKIA[0-9A-Z]{16}/g, '[REDACTED_AWS_KEY]');
}

export const TerminalPane = forwardRef<TerminalPaneHandle, TerminalPaneProps>(function TerminalPane(
  { themeMode, scrollbackLines, active, onData, onResize },
  ref,
) {
  const hostRef = useRef<HTMLDivElement>(null);
  const termRef = useRef<Terminal | null>(null);
  const fitRef = useRef<FitAddon | null>(null);
  const searchRef = useRef<SearchAddon | null>(null);
  const onDataRef = useRef(onData);
  const onResizeRef = useRef(onResize);
  onDataRef.current = onData;
  onResizeRef.current = onResize;

  const [searchOpen, setSearchOpen] = useState(false);
  const [query, setQuery] = useState('');
  const findInputRef = useRef<HTMLInputElement>(null);

  useImperativeHandle(ref, () => ({
    write: (data: string) => termRef.current?.write(data),
    focus: () => termRef.current?.focus(),
    getTranscript: () => {
      const t = termRef.current;
      if (!t) return '';
      const buf = t.buffer.active;
      const lines: string[] = [];
      for (let i = 0; i < buf.length; i++) {
        const line = buf.getLine(i);
        if (line) lines.push(line.translateToString(true));
      }
      return redactTranscript(lines.join('\n'));
    },
    toggleSearch: () => {
      setSearchOpen((v) => {
        const next = !v;
        if (next) requestAnimationFrame(() => findInputRef.current?.focus());
        return next;
      });
    },
    getSize: () => ({
      cols: termRef.current?.cols ?? 80,
      rows: termRef.current?.rows ?? 24,
    }),
  }));

  useEffect(() => {
    const el = hostRef.current;
    if (!el) return;

    const effective = resolveEffectiveTheme(themeMode);
    const term = new Terminal({
      cursorBlink: true,
      scrollback: scrollbackLines,
      fontFamily: "'Cascadia Mono', 'JetBrains Mono', ui-monospace, Menlo, Consolas, monospace",
      fontSize: 13.5,
      lineHeight: 1.2,
      theme: effective === 'dark' ? DARK_THEME : LIGHT_THEME,
      allowProposedApi: false,
    });
    const fit = new FitAddon();
    const search = new SearchAddon();
    const links = new WebLinksAddon((_ev, uri) => {
      // Strictly allow only http:// and https:// URLs
      if (/^https?:\/\//i.test(uri)) {
        window.open(uri, '_blank', 'noopener,noreferrer');
      }
    });

    term.loadAddon(fit);
    term.loadAddon(search);
    term.loadAddon(links);
    term.open(el);
    fit.fit();
    onResizeRef.current(term.cols, term.rows);

    term.attachCustomKeyEventHandler((ev) => {
      if (ev.type !== 'keydown') return true;
      if (ev.ctrlKey && ev.shiftKey && ev.key.toLowerCase() === 'f') {
        ev.preventDefault();
        setSearchOpen(true);
        requestAnimationFrame(() => findInputRef.current?.focus());
        return false;
      }
      if (ev.ctrlKey && ev.shiftKey && ev.key.toLowerCase() === 'c') {
        const sel = term.getSelection();
        if (sel) navigator.clipboard.writeText(sel).catch(() => {});
        return false;
      }
      if (ev.ctrlKey && ev.shiftKey && ev.key.toLowerCase() === 'v') {
        navigator.clipboard
          .readText()
          .then((txt) => txt && onDataRef.current(txt))
          .catch(() => {});
        return false;
      }
      return true;
    });

    const dataSub = term.onData((data) => onDataRef.current(data));
    const resizeSub = term.onResize(({ cols, rows }) => onResizeRef.current(cols, rows));

    const ro = new ResizeObserver(() => {
      try {
        fit.fit();
      } catch {
        // ignore detached
      }
    });
    ro.observe(el);

    termRef.current = term;
    fitRef.current = fit;
    searchRef.current = search;

    return () => {
      ro.disconnect();
      dataSub.dispose();
      resizeSub.dispose();
      term.dispose();
      termRef.current = null;
      fitRef.current = null;
      searchRef.current = null;
    };
  }, [scrollbackLines]);

  useEffect(() => {
    const term = termRef.current;
    if (!term) return;
    term.options.theme = resolveEffectiveTheme(themeMode) === 'dark' ? DARK_THEME : LIGHT_THEME;
  }, [themeMode]);

  useEffect(() => {
    if (active && fitRef.current) {
      requestAnimationFrame(() => {
        try {
          fitRef.current?.fit();
          termRef.current?.focus();
        } catch {
          // ignore
        }
      });
    }
  }, [active]);

  return (
    <div className="terminal-pane-wrap">
      {searchOpen && (
        <div className="terminal-find-bar" role="search">
          <input
            ref={findInputRef}
            className="input mono"
            placeholder="Find in terminal..."
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              searchRef.current?.findNext(e.target.value);
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                if (e.shiftKey) searchRef.current?.findPrevious(query);
                else searchRef.current?.findNext(query);
              } else if (e.key === 'Escape') {
                setSearchOpen(false);
                termRef.current?.focus();
              }
            }}
          />
          <button
            type="button"
            className="btn btn-ghost btn-icon"
            aria-label="Previous match"
            onClick={() => searchRef.current?.findPrevious(query)}
          >
            <ChevronUp size={14} />
          </button>
          <button
            type="button"
            className="btn btn-ghost btn-icon"
            aria-label="Next match"
            onClick={() => searchRef.current?.findNext(query)}
          >
            <ChevronDown size={14} />
          </button>
          <button
            type="button"
            className="btn btn-ghost btn-icon"
            aria-label="Close find bar"
            onClick={() => {
              setSearchOpen(false);
              termRef.current?.focus();
            }}
          >
            <X size={14} />
          </button>
        </div>
      )}
      <div
        ref={hostRef}
        className="terminal-host"
        onContextMenu={(e) => {
          e.preventDefault();
          const sel = termRef.current?.getSelection();
          if (sel) {
            navigator.clipboard.writeText(sel).catch(() => {});
          } else {
            navigator.clipboard
              .readText()
              .then((txt) => txt && onDataRef.current(txt))
              .catch(() => {});
          }
        }}
      />
    </div>
  );
});
