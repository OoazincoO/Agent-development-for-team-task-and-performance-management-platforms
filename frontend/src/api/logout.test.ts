// @vitest-environment node
import { createServer, type Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { handleMockRequest } from '../../mock/routes.ts';
import { getState, resetMockState } from '../../mock/state.ts';

let server: Server;
let base: string;

beforeEach(async () => {
  resetMockState();
  server = createServer((req, res) => {
    void handleMockRequest(req, res);
  });
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address() as AddressInfo;
  base = `http://127.0.0.1:${address.port}`;
});

afterEach(async () => {
  await new Promise<void>((resolve, reject) =>
    server.close((error) => (error ? reject(error) : resolve())),
  );
});

function cookiePair(setCookies: string[], name: string): string {
  const line = setCookies.find((item) => item.startsWith(`${name}=`));
  if (!line) throw new Error(`missing ${name}`);
  return line.split(';')[0] ?? '';
}

describe('mock logout', () => {
  it('returns 204 and clears both cookies when the access token is already gone', async () => {
    const login = await fetch(`${base}/api/v1/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        tenantCode: 'demo',
        email: 'employee@example.com',
        password: 'demo-pass',
      }),
    });
    const loginBody = (await login.json()) as { accessToken: string };
    const setCookies = login.headers.getSetCookie();
    const refresh = cookiePair(setCookies, 'refresh_token');
    const csrf = cookiePair(setCookies, 'csrf_token');
    expect(setCookies.find((item) => item.startsWith('csrf_token='))).toContain('Path=/;');
    expect(setCookies.find((item) => item.startsWith('csrf_token='))).not.toContain('HttpOnly');
    expect(setCookies.find((item) => item.startsWith('refresh_token='))).toContain(
      'Path=/api/v1/auth',
    );
    expect(setCookies.find((item) => item.startsWith('refresh_token='))).toContain('HttpOnly');

    getState().accessTokens.delete(loginBody.accessToken);

    const csrfValue = decodeURIComponent(csrf.slice('csrf_token='.length));
    const logout = await fetch(`${base}/api/v1/auth/logout`, {
      method: 'POST',
      headers: {
        Cookie: `${refresh}; ${csrf}`,
        'X-CSRF-Token': csrfValue,
      },
    });
    expect(logout.status).toBe(204);
    const cleared = logout.headers.getSetCookie();
    expect(
      cleared.some((item) => item.startsWith('refresh_token=') && item.includes('Max-Age=0')),
    ).toBe(true);
    expect(
      cleared.some((item) => item.startsWith('csrf_token=') && item.includes('Max-Age=0')),
    ).toBe(true);

    const again = await fetch(`${base}/api/v1/auth/refresh`, {
      method: 'POST',
      headers: {
        Cookie: `${refresh}; ${csrf}`,
        'X-CSRF-Token': csrfValue,
      },
    });
    expect(again.status).toBe(401);
  });
});
