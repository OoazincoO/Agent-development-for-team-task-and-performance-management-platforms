import { randomUUID } from 'node:crypto';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { HttpError } from './types.ts';

export function sendJson(res: ServerResponse, status: number, body: unknown): void {
  res.statusCode = status;
  res.setHeader('Content-Type', 'application/json; charset=utf-8');
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.end(JSON.stringify(body));
}

export function sendEmpty(res: ServerResponse, status: number): void {
  res.statusCode = status;
  res.setHeader('Cache-Control', 'no-store');
  res.end();
}

export function errorBody(code: string, message: string, details: unknown = []) {
  return {
    code,
    message,
    traceId: `mock-${randomUUID()}`,
    details,
  };
}

export function sendError(
  res: ServerResponse,
  status: number,
  code: string,
  message: string,
  details: unknown = [],
): void {
  sendJson(res, status, errorBody(code, message, details));
}

export async function readJson(req: IncomingMessage): Promise<unknown> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of req) {
    const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
    size += buffer.length;
    if (size > 1_000_000) throw new HttpError(413, 'VALIDATION_ERROR', '请求体过大');
    chunks.push(buffer);
  }
  if (chunks.length === 0) return {};
  try {
    return JSON.parse(Buffer.concat(chunks).toString('utf8')) as unknown;
  } catch {
    throw new HttpError(400, 'VALIDATION_ERROR', '请求体不是合法 JSON');
  }
}

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function readString(value: unknown): string {
  return typeof value === 'string' ? value : '';
}

export function readCookie(header: string | undefined, name: string): string | undefined {
  if (!header) return undefined;
  for (const part of header.split(';')) {
    const [rawKey, ...rest] = part.trim().split('=');
    if (rawKey === name) return decodeURIComponent(rest.join('='));
  }
  return undefined;
}

function secureFlag(req: IncomingMessage): string {
  const forwarded = req.headers['x-forwarded-proto'];
  return forwarded === 'https' ? '; Secure' : '';
}

export function writeSessionCookies(
  req: IncomingMessage,
  res: ServerResponse,
  refreshToken: string,
  csrf: string,
): void {
  const secure = secureFlag(req);
  res.setHeader('Set-Cookie', [
    `refresh_token=${encodeURIComponent(refreshToken)}; HttpOnly; SameSite=Strict; Path=/api/v1/auth; Max-Age=604800${secure}`,
    `csrf_token=${encodeURIComponent(csrf)}; SameSite=Strict; Path=/; Max-Age=604800${secure}`,
  ]);
}

export function clearSessionCookies(req: IncomingMessage, res: ServerResponse): void {
  const secure = secureFlag(req);
  res.setHeader('Set-Cookie', [
    `refresh_token=; HttpOnly; SameSite=Strict; Path=/api/v1/auth; Max-Age=0${secure}`,
    `csrf_token=; SameSite=Strict; Path=/; Max-Age=0${secure}`,
  ]);
}
