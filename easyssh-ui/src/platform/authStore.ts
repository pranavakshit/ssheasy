import type { RecoveryMode } from './types';

export interface AccountUser {
  id: string;
  email: string;
  recoveryMode: RecoveryMode;
  totpEnabled: boolean;
}

export interface AuthState {
  accessToken: string | null;
  user: AccountUser | null;
}

const AUTH_CHANNEL = 'easyssh_auth';

// Strictly in-memory ONLY — never persisted to localStorage, sessionStorage, or IndexedDB.
let state: AuthState = { accessToken: null, user: null };
const listeners = new Set<(s: AuthState) => void>();
let channel: BroadcastChannel | null = null;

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
  if (typeof window !== 'undefined' && window.location.protocol.startsWith('http')) {
    return window.location.origin;
  }
  return 'https://easyssh.pranavakshit.in';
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
    headers.set('X-EasySSH-Client', 'easyssh-ui/1.1');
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
  try {
    const resp = await fetch(`${apiBase}/v1/auth/refresh`, {
      method: 'POST',
      headers: { 'X-EasySSH-Client': 'easyssh-ui/1.1' },
      credentials: 'include',
    });
    if (!resp.ok) return false;
    const data = await resp.json();
    if (data?.accessToken && data?.user) {
      setAuthState({ accessToken: data.accessToken, user: data.user });
      return true;
    }
    return false;
  } catch {
    return false;
  }
}
