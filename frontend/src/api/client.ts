// Single fetch wrapper for every REST call: adds Authorization, parses JSON,
// refreshes the token before expiry and redirects to /login on 401.
import { message } from 'antd';

export interface AuthUser {
  id?: number;
  login: string;
  fullName?: string;
  role: string;
  roleName?: string;
}

export interface LoginResponse {
  token: string;
  tokenType?: string;
  expiresAt?: string | number;
  user?: AuthUser;
}

const TOKEN_KEY = 'monitoring.token';
const EXPIRES_KEY = 'monitoring.expiresAt';
const USER_KEY = 'monitoring.user';

export class ApiError extends Error {
  status: number;
  body: unknown;
  constructor(status: number, msg: string, body?: unknown) {
    super(msg);
    this.status = status;
    this.body = body;
  }
}

type Listener = () => void;
const listeners = new Set<Listener>();
export function onAuthChange(l: Listener): () => void {
  listeners.add(l);
  return () => listeners.delete(l);
}
function emitAuth() {
  listeners.forEach((l) => l());
}

export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY);
}

export function getStoredUser(): AuthUser | null {
  const raw = localStorage.getItem(USER_KEY);
  if (!raw) return null;
  try {
    return JSON.parse(raw) as AuthUser;
  } catch {
    return null;
  }
}

/** Decode JWT payload (no verification; only for exp/sub/role fallback). */
export function decodeJwt(token: string): Record<string, unknown> | null {
  try {
    const part = token.split('.')[1];
    const json = atob(part.replace(/-/g, '+').replace(/_/g, '/'));
    return JSON.parse(decodeURIComponent(escape(json)));
  } catch {
    return null;
  }
}

function expiryMs(resp: LoginResponse): number | null {
  if (resp.expiresAt != null) {
    const v = typeof resp.expiresAt === 'number' ? resp.expiresAt : Date.parse(resp.expiresAt);
    if (!Number.isNaN(v)) return v < 1e12 ? v * 1000 : v;
  }
  const p = decodeJwt(resp.token);
  if (p && typeof p.exp === 'number') return p.exp * 1000;
  return null;
}

export function storeAuth(resp: LoginResponse): AuthUser {
  localStorage.setItem(TOKEN_KEY, resp.token);
  const exp = expiryMs(resp);
  if (exp) localStorage.setItem(EXPIRES_KEY, String(exp));
  else localStorage.removeItem(EXPIRES_KEY);
  let user = resp.user;
  if (!user) {
    const p = decodeJwt(resp.token) || {};
    user = { login: String(p.sub ?? ''), role: String(p.role ?? '') };
  }
  user = { ...user, role: String(user.role ?? '').replace(/^ROLE_/, '').toUpperCase() };
  localStorage.setItem(USER_KEY, JSON.stringify(user));
  scheduleRefresh();
  emitAuth();
  return user;
}

export function clearAuth() {
  localStorage.removeItem(TOKEN_KEY);
  localStorage.removeItem(EXPIRES_KEY);
  localStorage.removeItem(USER_KEY);
  if (refreshTimer) clearTimeout(refreshTimer);
  refreshTimer = undefined;
  emitAuth();
}

let refreshTimer: ReturnType<typeof setTimeout> | undefined;
let refreshing: Promise<boolean> | null = null;

export async function refreshToken(): Promise<boolean> {
  if (refreshing) return refreshing;
  const token = getToken();
  if (!token) return false;
  refreshing = (async () => {
    try {
      const res = await fetch('/api/auth/refresh', {
        method: 'POST',
        headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
        body: JSON.stringify({ token }),
      });
      if (!res.ok) return false;
      const data = (await res.json()) as LoginResponse;
      if (!data?.token) return false;
      // keep the stored user if refresh does not return it
      storeAuth({ ...data, user: data.user ?? getStoredUser() ?? undefined });
      return true;
    } catch {
      return false;
    } finally {
      refreshing = null;
    }
  })();
  return refreshing;
}

/** Refresh 5 minutes before expiry (or at half of the remaining time if shorter). */
export function scheduleRefresh() {
  if (refreshTimer) clearTimeout(refreshTimer);
  const exp = Number(localStorage.getItem(EXPIRES_KEY));
  if (!exp || !getToken()) return;
  const left = exp - Date.now();
  if (left <= 0) {
    clearAuth();
    return;
  }
  const delay = Math.max(5_000, left > 10 * 60_000 ? left - 5 * 60_000 : left / 2);
  refreshTimer = setTimeout(async () => {
    const ok = await refreshToken();
    if (!ok && Date.now() >= exp) handleUnauthorized();
  }, Math.min(delay, 2_000_000_000));
}

function handleUnauthorized() {
  clearAuth();
  if (!location.pathname.startsWith('/login')) {
    const back = encodeURIComponent(location.pathname + location.search);
    location.assign(`/login?expired=1&next=${back}`);
  }
}

export interface RequestOptions {
  method?: string;
  body?: unknown;
  query?: Record<string, string | number | boolean | undefined | null>;
  /** do not show antd error message */
  silent?: boolean;
  /** response type */
  as?: 'json' | 'blob' | 'text';
  /** cancels the request; an aborted request rejects with an AbortError (never with an ApiError) */
  signal?: AbortSignal;
}

export function isAbortError(e: unknown): boolean {
  return !!e && typeof e === 'object' && (e as { name?: string }).name === 'AbortError';
}

function buildUrl(path: string, query?: RequestOptions['query']): string {
  const url = path.startsWith('/api') ? path : `/api${path.startsWith('/') ? '' : '/'}${path}`;
  if (!query) return url;
  const qs = Object.entries(query)
    .filter(([, v]) => v !== undefined && v !== null && v !== '')
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
    .join('&');
  return qs ? `${url}?${qs}` : url;
}

async function errorText(res: Response): Promise<{ text: string; body: unknown }> {
  let body: unknown = null;
  let text = `${res.status} ${res.statusText}`;
  try {
    const raw = await res.text();
    try {
      body = JSON.parse(raw);
      const b = body as Record<string, unknown>;
      const m = b.message || b.detail || b.error || b.title;
      if (m) text = `${res.status}: ${m}`;
    } catch {
      if (raw && raw.length < 300) text = `${res.status}: ${raw}`;
    }
  } catch {
    /* ignore */
  }
  return { text, body };
}

export async function request<T = unknown>(path: string, opts: RequestOptions = {}): Promise<T> {
  const doFetch = () => {
    const headers: Record<string, string> = { Accept: opts.as === 'blob' ? '*/*' : 'application/json' };
    const token = getToken();
    if (token) headers.Authorization = `Bearer ${token}`;
    let body: BodyInit | undefined;
    if (opts.body !== undefined) {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(opts.body);
    }
    return fetch(buildUrl(path, opts.query), { method: opts.method ?? 'GET', headers, body, signal: opts.signal });
  };
  let res: Response;
  try {
    res = await doFetch();
  } catch (e) {
    if (isAbortError(e)) throw e;
    if (!opts.silent) message.error(`Сервер недоступен: ${(e as Error).message}`);
    throw new ApiError(0, (e as Error).message);
  }
  if (res.status === 401 && !path.includes('/auth/login')) {
    // try a single refresh, then give up
    if (await refreshToken()) {
      res = await doFetch();
    }
    if (res.status === 401) {
      handleUnauthorized();
      throw new ApiError(401, 'Сеанс истёк');
    }
  }
  if (!res.ok) {
    const { text, body } = await errorText(res);
    const msg = res.status === 403 ? 'Недостаточно прав (403)' : `Ошибка запроса: ${text}`;
    if (!opts.silent) message.error(msg);
    throw new ApiError(res.status, msg, body);
  }
  if (opts.as === 'blob') return (await res.blob()) as T;
  if (opts.as === 'text') return (await res.text()) as T;
  if (res.status === 204) return undefined as T;
  const raw = await res.text();
  if (!raw) return undefined as T;
  try {
    return JSON.parse(raw) as T;
  } catch {
    return raw as T;
  }
}

export const api = {
  get: <T = unknown>(path: string, query?: RequestOptions['query'], o: Partial<RequestOptions> = {}) =>
    request<T>(path, { ...o, query }),
  post: <T = unknown>(path: string, body?: unknown, o: Partial<RequestOptions> = {}) =>
    request<T>(path, { ...o, method: 'POST', body: body ?? {} }),
  put: <T = unknown>(path: string, body?: unknown, o: Partial<RequestOptions> = {}) =>
    request<T>(path, { ...o, method: 'PUT', body: body ?? {} }),
  blob: (path: string, query?: RequestOptions['query']) => request<Blob>(path, { query, as: 'blob' }),
};

/** Fetch a file with the auth header and either save it or open it in a new tab. */
export async function downloadFile(path: string, filename: string, open = false) {
  const blob = await api.blob(path);
  const url = URL.createObjectURL(blob);
  if (open) {
    const w = window.open(url, '_blank');
    if (!w) message.warning('Браузер заблокировал новое окно');
  } else {
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
  }
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

/** Accept either a plain array or a Spring page {content:[...]} or {items:[...]}. */
export function asArray<T>(data: unknown): T[] {
  if (Array.isArray(data)) return data as T[];
  if (data && typeof data === 'object') {
    const d = data as Record<string, unknown>;
    for (const k of ['content', 'items', 'data', 'results']) if (Array.isArray(d[k])) return d[k] as T[];
  }
  return [];
}
