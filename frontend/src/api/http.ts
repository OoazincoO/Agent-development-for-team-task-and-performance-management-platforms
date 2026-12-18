import { readCsrfToken } from './csrf';
import { ApiError, type ApiFieldError } from './errors';

interface HttpDeps {
  getAccessToken: () => string | null;
  getAccessExpiresAt: () => number;
  refresh: () => Promise<boolean>;
  onUnauthorized: () => void;
}

interface RequestOptions {
  method?: string;
  body?: unknown;
  auth?: boolean;
  csrf?: boolean;
  retryOnUnauthorized?: boolean;
  idempotent?: boolean;
  retried?: boolean;
}

const deps: HttpDeps = {
  getAccessToken: () => null,
  getAccessExpiresAt: () => 0,
  refresh: async () => false,
  onUnauthorized: () => {},
};

export function configureHttp(next: HttpDeps): void {
  deps.getAccessToken = next.getAccessToken;
  deps.getAccessExpiresAt = next.getAccessExpiresAt;
  deps.refresh = next.refresh;
  deps.onUnauthorized = next.onUnauthorized;
}

function apiBase(): string {
  const configured = import.meta.env.VITE_API_BASE_URL;
  const value = configured && configured.length > 0 ? configured : '/api/v1';
  return value.replace(/\/$/, '');
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

export function requestCredentials(path: string, base: string): RequestCredentials {
  const crossOrigin = /^https?:\/\//i.test(base);
  if (crossOrigin && path.startsWith('/auth/')) return 'include';
  return 'same-origin';
}

function readDetails(value: unknown): ApiFieldError[] {
  if (!Array.isArray(value)) return [];
  return value.flatMap((item) => {
    if (!isRecord(item) || typeof item.field !== 'string' || typeof item.message !== 'string') {
      return [];
    }
    return [{ field: item.field, message: item.message }];
  });
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const useAuth = options.auth !== false;
  const token = deps.getAccessToken();
  const expiresAt = deps.getAccessExpiresAt();
  if (
    useAuth &&
    token &&
    options.retryOnUnauthorized !== false &&
    !options.retried &&
    expiresAt > 0 &&
    expiresAt - Date.now() < 30_000
  ) {
    const refreshed = await deps.refresh();
    if (!refreshed) {
      deps.onUnauthorized();
      throw new ApiError('未登录或登录已过期', 401, 'UNAUTHORIZED', '');
    }
  }

  const sentToken = useAuth ? deps.getAccessToken() : null;
  const headers = new Headers();
  headers.set('Accept', 'application/json');
  if (options.body !== undefined) headers.set('Content-Type', 'application/json');
  if (sentToken) headers.set('Authorization', `Bearer ${sentToken}`);
  if (options.csrf) {
    const csrf = readCsrfToken();
    if (csrf) headers.set('X-CSRF-Token', csrf);
  }
  if (options.idempotent) headers.set('Idempotency-Key', crypto.randomUUID());

  const base = apiBase();
  const response = await fetch(`${base}${path}`, {
    method: options.method ?? 'GET',
    headers,
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
    credentials: requestCredentials(path, base),
  });

  const text = await response.text();
  const payload: unknown = text ? parseJson(text) : null;
  const record = isRecord(payload) ? payload : {};
  const code = typeof record.code === 'string' ? record.code : 'HTTP_ERROR';

  if (response.status === 401 && options.retryOnUnauthorized !== false && !options.retried) {
    if (code === 'TOKEN_REVOKED' || code === 'REFRESH_REUSED') {
      deps.onUnauthorized();
    } else {
      const current = deps.getAccessToken();
      if (sentToken && current && current !== sentToken) {
        return request<T>(path, { ...options, retried: true });
      }
      const refreshed = await deps.refresh();
      if (refreshed) return request<T>(path, { ...options, retried: true });
      deps.onUnauthorized();
    }
  }

  if (!response.ok) {
    const message = typeof record.message === 'string' ? record.message : '请求失败';
    const traceId = typeof record.traceId === 'string' ? record.traceId : '';
    throw new ApiError(message, response.status, code, traceId, readDetails(record.details));
  }
  return payload as T;
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return null;
  }
}
