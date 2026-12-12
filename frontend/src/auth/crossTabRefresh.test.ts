import { describe, expect, it, vi } from 'vitest';
import type { LoginResult } from '@/api/types';
import {
  refreshAcrossTabs,
  type RefreshBus,
  type RefreshLock,
  type SharedSession,
} from './crossTabRefresh';

const session = (token: string): LoginResult => ({
  accessToken: token,
  tokenType: 'Bearer',
  expiresIn: 900,
  user: {
    id: '31',
    name: '林晓',
    tenantId: '1',
    deptId: '3',
    status: 'ACTIVE',
    roles: ['EMPLOYEE'],
    permissions: [],
    dataScope: 'SELF',
    platformAdmin: false,
  },
});

function mutex(): RefreshLock {
  let tail = Promise.resolve();
  return {
    request: (_name, task) => {
      const run = tail.then(task, task);
      tail = run.then(
        () => undefined,
        () => undefined,
      );
      return run;
    },
  };
}

describe('refreshAcrossTabs', () => {
  it('lets the second caller reuse the session published by the first', async () => {
    let current: SharedSession | null = null;
    const bus: RefreshBus = {
      latest: () => current,
      publish: (shared) => {
        current = shared;
      },
    };
    const run = vi.fn(async () => session('new-token'));
    const lock = mutex();
    let csrf = 'old-csrf';
    const first = refreshAcrossTabs(
      'old-csrf',
      async () => {
        const result = await run();
        csrf = 'new-csrf';
        return result;
      },
      lock,
      bus,
      () => csrf,
    );
    const second = refreshAcrossTabs('old-csrf', run, lock, bus, () => csrf);
    const [a, b] = await Promise.all([first, second]);
    expect(run).toHaveBeenCalledTimes(1);
    expect(a.accessToken).toBe('new-token');
    expect(b.accessToken).toBe('new-token');
  });
});
