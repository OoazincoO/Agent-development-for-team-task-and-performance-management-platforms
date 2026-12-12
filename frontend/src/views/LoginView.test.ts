import { flushPromises, mount } from '@vue/test-utils';
import ElementPlus from 'element-plus';
import { createPinia } from 'pinia';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { loginRequest } from '@/api/auth';
import { ApiError } from '@/api/errors';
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

  it('asks for a one-time code after TOTP_REQUIRED and sends it on the next submit', async () => {
    vi.stubEnv('VITE_MULTI_TENANT', 'false');
    vi.stubEnv('VITE_DEFAULT_TENANT_CODE', 'acme');
    vi.mocked(loginRequest)
      .mockRejectedValueOnce(new ApiError('需要二次验证', 401, 'TOTP_REQUIRED', 'trace-otp', []))
      .mockResolvedValueOnce(session);
    const wrapper = mountLogin();
    await submit(wrapper, 'admin@company.test', 'secret-pass');
    expect(wrapper.text()).toContain('追踪号 trace-otp');
    await wrapper.get('input[autocomplete="one-time-code"]').setValue('123456');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(loginRequest).toHaveBeenLastCalledWith(
      expect.objectContaining({ otp: '123456', email: 'admin@company.test' }),
    );
  });

  it('clears the one-time code when it is invalid', async () => {
    vi.stubEnv('VITE_MULTI_TENANT', 'false');
    vi.stubEnv('VITE_DEFAULT_TENANT_CODE', 'acme');
    vi.mocked(loginRequest)
      .mockRejectedValueOnce(new ApiError('需要二次验证', 401, 'TOTP_REQUIRED', 'trace-1', []))
      .mockRejectedValueOnce(new ApiError('动态验证码不正确', 401, 'TOTP_INVALID', 'trace-2', []));
    const wrapper = mountLogin();
    await submit(wrapper, 'admin@company.test', 'secret-pass');
    await wrapper.get('input[autocomplete="one-time-code"]').setValue('000000');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(
      (wrapper.get('input[autocomplete="one-time-code"]').element as HTMLInputElement).value,
    ).toBe('');
    expect(wrapper.text()).toContain('追踪号 trace-2');
  });

  it('clears the one-time code and asks to wait when TOTP_REUSED', async () => {
    vi.stubEnv('VITE_MULTI_TENANT', 'false');
    vi.stubEnv('VITE_DEFAULT_TENANT_CODE', 'acme');
    vi.mocked(loginRequest)
      .mockRejectedValueOnce(new ApiError('需要二次验证', 401, 'TOTP_REQUIRED', 'trace-1', []))
      .mockRejectedValueOnce(new ApiError('二次验证码已使用', 401, 'TOTP_REUSED', 'trace-reused', []));
    const wrapper = mountLogin();
    await submit(wrapper, 'admin@company.test', 'secret-pass');
    await wrapper.get('input[autocomplete="one-time-code"]').setValue('123456');
    await wrapper.get('form').trigger('submit');
    await flushPromises();

    expect(
      (wrapper.get('input[autocomplete="one-time-code"]').element as HTMLInputElement).value,
    ).toBe('');
    expect(wrapper.text()).toContain('验证码已使用，请等下一个验证码（追踪号 trace-reused）');
    expect(wrapper.text()).not.toContain('动态验证码不正确');
    expect(wrapper.text()).not.toContain('二次验证码已使用');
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
