import type { ThemeMode } from './types';

const STORAGE_KEY = 'easyssh_theme';

export function getStoredTheme(): ThemeMode {
  try {
    const v = localStorage.getItem(STORAGE_KEY);
    if (v === 'light' || v === 'dark') return v;
  } catch {
    // ignore blocked storage
  }
  return 'system';
}

export function getSystemPrefersDark(): boolean {
  return window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? true;
}

export function resolveEffectiveTheme(mode: ThemeMode): 'light' | 'dark' {
  if (mode === 'light' || mode === 'dark') return mode;
  return getSystemPrefersDark() ? 'dark' : 'light';
}

export function applyTheme(mode: ThemeMode): void {
  try {
    if (mode === 'system') {
      localStorage.removeItem(STORAGE_KEY);
    } else {
      localStorage.setItem(STORAGE_KEY, mode);
    }
  } catch {
    // ignore blocked storage
  }
  const meta = document.querySelector<HTMLMetaElement>('meta[name="color-scheme"]');
  if (meta) {
    meta.content = mode === 'system' ? 'light dark' : mode;
  }
}

export function subscribeThemeChanges(onChange: () => void): () => void {
  const mql = window.matchMedia?.('(prefers-color-scheme: dark)');
  const onStorage = (e: StorageEvent) => {
    if (e.key === STORAGE_KEY) {
      applyTheme(getStoredTheme());
      onChange();
    }
  };
  mql?.addEventListener('change', onChange);
  window.addEventListener('storage', onStorage);
  return () => {
    mql?.removeEventListener('change', onChange);
    window.removeEventListener('storage', onStorage);
  };
}
