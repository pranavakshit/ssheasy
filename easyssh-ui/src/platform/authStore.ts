import type { RecoveryMode } from './types';

export interface AccountUser {
  id: string;
  email: string;
  recoveryMode: RecoveryMode;
  totpEnabled: boolean;
  deletionRequestedAt?: string | null;
  deletionScheduledAt?: string | null;
  selfCancelAllowed?: boolean;
  lastActivityAt?: string | null;
  inactivityDeleteDays?: number | null;
  neverDeleteApproved?: boolean;
  isOwner?: boolean;
  acceptedLegalVersion?: string | null;
}

export interface AuthState {
  accessToken: string | null;
  user: AccountUser | null;
}

interface TauriTokens {
  refreshToken?: string | null;
  trustedDeviceToken?: string | null;
}

const AUTH_CHANNEL = 'easyssh_auth';

// Access token stays strictly in RAM ONLY — never written to localStorage/IndexedDB.
// On Web, refreshToken & trustedDeviceToken live ONLY in HttpOnly SameSite=Strict Secure cookies.
// On Desktop (Tauri), refreshToken & trustedDeviceToken are encrypted via Windows DPAPI in Rust.
let state: AuthState = { accessToken: null, user: null };
const listeners = new Set<(s: AuthState) => void>();
let channel: BroadcastChannel | null = null;
let refreshInFlight: Promise<boolean> | null = null;

function isDesktopTauri(): boolean {
  return typeof window !== 'undefined' && typeof window.__TAURI_INTERNALS__?.invoke === 'function';
}

export function clientHeaderValue(): string {
  const version = typeof __EASYSSH_VERSION__ === 'string' ? __EASYSSH_VERSION__ : '2.0.0';
  return isDesktopTauri() ? `easyssh-desktop/${version}` : `easyssh-ui/${version}`;
}

async function desktopGetTokens(): Promise<TauriTokens> {
  if (!isDesktopTauri()) return {};
  try {
    return await window.__TAURI_INTERNALS__!.invoke<TauriTokens>('auth_get_tokens');
  } catch {
    return {};
  }
}

export async function getDesktopRefreshToken(): Promise<string | null> {
  const t = await desktopGetTokens();
  return t.refreshToken ?? null;
}

export async function getDesktopTrusted2faToken(): Promise<string | null> {
  const t = await desktopGetTokens();
  return t.trustedDeviceToken ?? null;
}

export async function persistNativeAuthTokens(
  refreshToken?: string | null,
  trustedDeviceToken?: string | null,
): Promise<void> {
  if (!isDesktopTauri()) return;
  if (refreshToken == null && trustedDeviceToken == null) return;
  try {
    await window.__TAURI_INTERNALS__!.invoke('auth_save_tokens', {
      refreshToken: refreshToken ?? null,
      trustedDeviceToken: trustedDeviceToken ?? null,
    });
  } catch {
    // non-fatal
  }
}

export async function clearNativeAuthTokens(clearTrusted2fa = false): Promise<void> {
  if (!isDesktopTauri()) return;
  try {
    await window.__TAURI_INTERNALS__!.invoke('auth_clear_tokens', { clearTrusted2fa });
  } catch {
    // non-fatal
  }
}

function ensureChannel(): BroadcastChannel | null {
  if (typeof BroadcastChannel === 'undefined') return null;
  if (!channel) {
    channel = new BroadcastChannel(AUTH_CHANNEL);
    channel.onmessage = (ev) => {
      if (ev.data === 'logout' && (state.accessToken || state.user)) {
        state = { accessToken: null, user: null };
        notify();
      }
    };
  }
  return channel;
}

function notify() {
  for (const fn of listeners) {
    fn(state);
  }
}

export function getAuthState(): AuthState {
  ensureChannel();
  return state;
}

export function getAccessToken(): string | null {
  return state.accessToken;
}

export function setAuthState(next: AuthState) {
  ensureChannel();
  state = next;
  notify();
}

export function updateAuthUser(patch: Partial<AccountUser>) {
  if (!state.user) return;
  state = { ...state, user: { ...state.user, ...patch } };
  notify();
}

export function clearAuthState(broadcast = true) {
  state = { accessToken: null, user: null };
  if (broadcast) {
    ensureChannel()?.postMessage('logout');
  }
  notify();
}

export function subscribeAuth(listener: (s: AuthState) => void): () => void {
  ensureChannel();
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

export function buildApiBase(syncServerUrl: string): string {
  const clean = syncServerUrl.trim().replace(/\/+$/, '');
  if (clean) return clean;
  if (
    !isDesktopTauri() &&
    typeof window !== 'undefined' &&
    window.location.protocol.startsWith('http')
  ) {
    return window.location.origin;
  }
  return 'https://api.pranavakshit.in/easyssh';
}

export function buildWsRelayUrl(syncServerUrl: string): string {
  const base = buildApiBase(syncServerUrl);
  const ws = base.replace(/^https:/i, 'wss:').replace(/^http:/i, 'ws:');
  return `${ws}/ws/ssh`;
}

export async function apiFetch(
  apiBase: string,
  path: string,
  init: RequestInit = {},
  retryOn401 = true,
): Promise<Response> {
  const headers = new Headers(init.headers);
  if (!headers.has('X-EasySSH-Client')) {
    headers.set('X-EasySSH-Client', clientHeaderValue());
  }
  if (init.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  if (state.accessToken) {
    headers.set('Authorization', `Bearer ${state.accessToken}`);
  }
  const resp = await fetch(`${apiBase}${path}`, {
    ...init,
    headers,
    credentials: 'include',
  });
  if (resp.status === 401 && retryOn401 && path !== '/v1/auth/refresh' && path !== '/v1/auth/login') {
    const refreshed = await tryRefreshSession(apiBase);
    if (refreshed) {
      return apiFetch(apiBase, path, init, false);
    }
  }
  return resp;
}

export async function tryRefreshSession(apiBase: string): Promise<boolean> {
  if (refreshInFlight) return refreshInFlight;
  refreshInFlight = (async () => {
    try {
      const desktop = isDesktopTauri();
      const stored = desktop ? await desktopGetTokens() : {};
      if (desktop && !stored.refreshToken) {
        return false;
      }
      const resp = await fetch(`${apiBase}/v1/auth/refresh`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-EasySSH-Client': clientHeaderValue(),
        },
        credentials: 'include',
        body: desktop
          ? JSON.stringify({ refreshToken: stored.refreshToken, deviceLabel: 'EasySSH Windows' })
          : undefined,
      });
      if (!resp.ok) {
        if (desktop && resp.status === 401) {
          await clearNativeAuthTokens(false);
        }
        return false;
      }
      const data = await resp.json();
      if (data?.accessToken && data?.user) {
        if (desktop && data.refreshToken) {
          await persistNativeAuthTokens(data.refreshToken, null);
        }
        setAuthState({ accessToken: data.accessToken, user: data.user });
        return true;
      }
      return false;
    } catch {
      return false;
    } finally {
      refreshInFlight = null;
    }
  })();
  return refreshInFlight;
}
