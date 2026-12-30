import { readCsrfToken } from './csrf';
import { ApiError, type ApiFieldError } from './errors';

interface HttpDeps {
  getAccessToken: () => string | null;
  getAccessExpiresAt: () => number;
  refresh: () => Promise<boolean>;
  onUnauthorized: () => void;
}

export interface RequestOptions {
  method?: string;
  body?: unknown;
  auth?: boolean;
  csrf?: boolean;
  retryOnUnauthorized?: boolean;
  idempotent?: boolean;
  retried?: boolean;
  baseUrl?: string;
  headers?: Record<string, string>;
  accept?: string;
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

export function apiBase(): string {
  const configured = import.meta.env.VITE_API_BASE_URL;
  const value = configured && configured.length > 0 ? configured : '/api/v1';
  return value.replace(/\/$/, '');
}

export function aiApiBase(): string {
  const configured = import.meta.env.VITE_AI_API_BASE_URL;
  const value = configured && configured.length > 0 ? configured : '/api/ai/v1';
  return value.replace(/\/$/, '');
}

export function adminApiBase(): string {
  const configured = import.meta.env.VITE_ADMIN_API_BASE_URL;
  const value = configured && configured.length > 0 ? configured : '/admin/v1';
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

async function ensureFreshToken(options: RequestOptions): Promise<void> {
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
}

function buildHeaders(options: RequestOptions, sentToken: string | null): Headers {
  const headers = new Headers();
  headers.set('Accept', options.accept ?? 'application/json');
  if (options.body !== undefined) headers.set('Content-Type', 'application/json');
  if (sentToken) headers.set('Authorization', `Bearer ${sentToken}`);
  if (options.csrf) {
    const csrf = readCsrfToken();
    if (csrf) headers.set('X-CSRF-Token', csrf);
  }
  if (options.idempotent) headers.set('Idempotency-Key', crypto.randomUUID());
  if (options.headers) {
    for (const [key, value] of Object.entries(options.headers)) headers.set(key, value);
  }
  return headers;
}

async function authorizedFetch(path: string, options: RequestOptions): Promise<Response> {
  await ensureFreshToken(options);
  const useAuth = options.auth !== false;
  const sentToken = useAuth ? deps.getAccessToken() : null;
  const base = (options.baseUrl ?? apiBase()).replace(/\/$/, '');
  const response = await fetch(`${base}${path}`, {
    method: options.method ?? 'GET',
    headers: buildHeaders(options, sentToken),
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
    credentials: requestCredentials(path, base),
  });

  if (response.status === 401 && options.retryOnUnauthorized !== false && !options.retried) {
    const current = deps.getAccessToken();
    if (sentToken && current && current !== sentToken) {
      return authorizedFetch(path, { ...options, retried: true });
    }
    const refreshed = await deps.refresh();
    if (refreshed) return authorizedFetch(path, { ...options, retried: true });
    deps.onUnauthorized();
  }
  return response;
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const response = await authorizedFetch(path, options);
  const text = await response.text();
  const payload: unknown = text ? parseJson(text) : null;
  const record = isRecord(payload) ? payload : {};
  const code = typeof record.code === 'string' ? record.code : 'HTTP_ERROR';

  if (response.status === 401 && options.retryOnUnauthorized !== false && !options.retried) {
    if (code === 'TOKEN_REVOKED' || code === 'REFRESH_REUSED') {
      deps.onUnauthorized();
    }
  }

  if (!response.ok) {
    const message = typeof record.message === 'string' ? record.message : '请求失败';
    const traceId =
      typeof record.traceId === 'string'
        ? record.traceId
        : (response.headers.get('X-Trace-Id') ?? '');
    throw new ApiError(message, response.status, code, traceId, readDetails(record.details));
  }
  if (response.status === 204) return undefined as T;
  return payload as T;
}

export interface SseHandlers {
  onEvent: (event: string, data: unknown) => void;
}

export async function streamSse(
  path: string,
  body: unknown,
  handlers: SseHandlers,
  options: RequestOptions = {},
): Promise<void> {
  const response = await authorizedFetch(path, {
    ...options,
    method: 'POST',
    body,
    accept: 'text/event-stream',
  });
  if (!response.ok) {
    const text = await response.text();
    const payload: unknown = text ? parseJson(text) : null;
    const record = isRecord(payload) ? payload : {};
    throw new ApiError(
      typeof record.message === 'string' ? record.message : 'AI 服务请求失败',
      response.status,
      typeof record.code === 'string' ? record.code : 'HTTP_ERROR',
      typeof record.traceId === 'string' ? record.traceId : (response.headers.get('X-Trace-Id') ?? ''),
      readDetails(record.details),
    );
  }
  if (!response.body) {
    throw new ApiError('AI 服务没有返回数据流', 502, 'BAD_RESPONSE', '');
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  while (true) {
    const chunk = await reader.read();
    if (chunk.done) break;
    buffer += decoder.decode(chunk.value, { stream: true });
    buffer = consumeSse(buffer, handlers);
  }
  consumeSse(`${buffer}\n\n`, handlers);
}

export function consumeSse(buffer: string, handlers: SseHandlers): string {
  const parts = buffer.split('\n\n');
  const rest = parts.pop() ?? '';
  for (const block of parts) {
    let event = 'message';
    const dataLines: string[] = [];
    for (const raw of block.split('\n')) {
      const line = raw.replace(/\r$/, '');
      if (line.startsWith('event:')) event = line.slice(6).trim();
      if (line.startsWith('data:')) dataLines.push(line.slice(5).trim());
    }
    if (dataLines.length === 0) continue;
    const text = dataLines.join('\n');
    handlers.onEvent(event, parseJson(text) ?? text);
  }
  return rest;
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return null;
  }
}
