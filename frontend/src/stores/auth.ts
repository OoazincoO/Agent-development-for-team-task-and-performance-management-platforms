import { defineStore } from 'pinia';
import { ref } from 'vue';
import { loginRequest, logoutRequest, refreshRequest, type LoginInput } from '@/api/auth';
import { readCsrfToken } from '@/api/csrf';
import { ApiError } from '@/api/errors';
import { browserRefreshBus, browserRefreshLock, refreshAcrossTabs } from '@/auth/crossTabRefresh';
import type { LoginResult, PublicUser } from '@/api/types';

const refreshLock = browserRefreshLock();
const refreshBus = browserRefreshBus();

export const useAuthStore = defineStore('auth', () => {
  const accessToken = ref<string | null>(null);
  const accessExpiresAt = ref(0);
  const user = ref<PublicUser | null>(null);
  let refreshInflight: Promise<boolean> | null = null;

  function setSession(result: LoginResult) {
    accessToken.value = result.accessToken;
    accessExpiresAt.value = Date.now() + result.expiresIn * 1000;
    user.value = result.user;
  }

  function clearSession() {
    accessToken.value = null;
    accessExpiresAt.value = 0;
    user.value = null;
  }

  async function login(input: LoginInput) {
    setSession(await loginRequest(input));
  }

  async function logout() {
    try {
      await logoutRequest();
    } finally {
      clearSession();
    }
  }

  function tryRefresh(): Promise<boolean> {
    if (!refreshInflight) {
      const csrfBefore = readCsrfToken();
      refreshInflight = refreshAcrossTabs(
        csrfBefore,
        refreshRequest,
        refreshLock,
        refreshBus,
        readCsrfToken,
      )
        .then((result) => {
          setSession(result);
          return true;
        })
        .catch((error: unknown) => {
          if (error instanceof ApiError && (error.status === 401 || error.status === 403)) {
            clearSession();
          }
          return false;
        })
        .finally(() => {
          refreshInflight = null;
        });
    }
    return refreshInflight;
  }

  return { accessToken, accessExpiresAt, user, login, logout, tryRefresh, clearSession };
});
