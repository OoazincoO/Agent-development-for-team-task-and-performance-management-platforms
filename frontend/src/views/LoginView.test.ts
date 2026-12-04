import { flushPromises, mount } from '@vue/test-utils';
import ElementPlus from 'element-plus';
import { createPinia } from 'pinia';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { loginRequest } from '@/api/auth';
import type { LoginResult } from '@/api/types';
import LoginView from './LoginView.vue';

vi.mock('@/api/auth', () => ({
  loginRequest: vi.fn(),
  fetchCaptcha: vi.fn(),
}));

const session: LoginResult = {
  accessToken: 'atk-test',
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
};

function mountLogin() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', component: LoginView },
      { path: '/board', component: { template: '<div>board</div>' } },
    ],
  });
  return mount(LoginView, {
    global: {
      plugins: [createPinia(), router, ElementPlus],
    },
  });
}

async function submit(wrapper: ReturnType<typeof mountLogin>, email: string, password: string) {
  await wrapper.get('input[autocomplete="username"]').setValue(email);
  await wrapper.get('input[autocomplete="current-password"]').setValue(password);
  await wrapper.get('form').trigger('submit');
  await flushPromises();
}

describe('LoginView tenant modes', () => {
  beforeEach(() => {
    vi.unstubAllEnvs();
    vi.mocked(loginRequest).mockReset();
    vi.mocked(loginRequest).mockResolvedValue(session);
  });

  it('sends the configured tenant code without showing the tenant field', async () => {
    vi.stubEnv('VITE_MULTI_TENANT', 'false');
    vi.stubEnv('VITE_DEFAULT_TENANT_CODE', 'demo');
    const wrapper = mountLogin();

    expect(wrapper.find('input[autocomplete="organization"]').exists()).toBe(false);
    expect(wrapper.text()).toContain('填写邮箱和密码');
    await submit(wrapper, 'employee@example.com', 'demo-pass');

    expect(loginRequest).toHaveBeenCalledWith(
      expect.objectContaining({
        tenantCode: 'demo',
        email: 'employee@example.com',
        password: 'demo-pass',
      }),
    );
  });

  it('shows and prefills the tenant field when multi-tenant mode is on', async () => {
    vi.stubEnv('VITE_MULTI_TENANT', 'true');
    vi.stubEnv('VITE_DEFAULT_TENANT_CODE', 'demo');
    const wrapper = mountLogin();
    const tenant = wrapper.get('input[autocomplete="organization"]');

    expect((tenant.element as HTMLInputElement).value).toBe('demo');
    await tenant.setValue('acme');
    await submit(wrapper, 'leader@example.com', 'demo-pass');

    expect(loginRequest).toHaveBeenCalledWith(
      expect.objectContaining({
        tenantCode: 'acme',
        email: 'leader@example.com',
        password: 'demo-pass',
      }),
    );
  });

  it('shows a config error instead of submitting an empty tenant code', async () => {
    vi.stubEnv('VITE_MULTI_TENANT', 'false');
    vi.stubEnv('VITE_DEFAULT_TENANT_CODE', '');
    const wrapper = mountLogin();

    expect(wrapper.text()).toContain('VITE_DEFAULT_TENANT_CODE');
    expect(wrapper.find('form').exists()).toBe(false);
    expect(loginRequest).not.toHaveBeenCalled();
  });
});
