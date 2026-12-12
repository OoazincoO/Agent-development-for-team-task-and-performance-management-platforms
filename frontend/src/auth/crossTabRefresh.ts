import type { LoginResult } from '@/api/types';

export interface RefreshLock {
  request<T>(name: string, task: () => Promise<T>): Promise<T>;
}

export interface SharedSession {
  csrf: string;
  result: LoginResult;
}

export interface RefreshBus {
  latest(): SharedSession | null;
  publish(session: SharedSession): void;
}

const LOCK_NAME = 'tt-auth-refresh';

export async function refreshAcrossTabs(
  csrfBefore: string,
  run: () => Promise<LoginResult>,
  lock: RefreshLock,
  bus: RefreshBus,
  csrfAfter: () => string,
): Promise<LoginResult> {
  return lock.request(LOCK_NAME, async () => {
    const shared = bus.latest();
    if (shared && shared.csrf && shared.csrf !== csrfBefore) return shared.result;
    const result = await run();
    bus.publish({ csrf: csrfAfter(), result });
    return result;
  });
}

export function browserRefreshLock(): RefreshLock {
  const locks = globalThis.navigator?.locks;
  if (!locks) return { request: (_name, task) => task() };
  return {
    request: <T>(_name: string, task: () => Promise<T>) =>
      locks.request(LOCK_NAME, () => task()) as Promise<T>,
  };
}

export function browserRefreshBus(): RefreshBus {
  let current: SharedSession | null = null;
  if (typeof BroadcastChannel === 'undefined') {
    return {
      latest: () => current,
      publish: (session) => {
        current = session;
      },
    };
  }
  const channel = new BroadcastChannel('tt-auth-session');
  channel.addEventListener('message', (event: MessageEvent<SharedSession>) => {
    if (event.data?.result?.accessToken && event.data.csrf) current = event.data;
  });
  return {
    latest: () => current,
    publish: (session) => {
      current = session;
      channel.postMessage(session);
    },
  };
}
