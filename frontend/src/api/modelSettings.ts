import { ApiError } from './errors';
import { adminApiBase, request } from './http';
import type { CredentialView, ModelSettingsView } from './types';

function adminHeaders(platformAdmin: boolean): Record<string, string> {
  return platformAdmin ? { 'X-Actor-Role': 'PLATFORM_ADMIN' } : {};
}

function adminRequest<T>(
  path: string,
  platformAdmin: boolean,
  options: Parameters<typeof request>[1] = {},
): Promise<T> {
  return request<T>(path, {
    ...options,
    baseUrl: adminApiBase(),
    headers: { ...adminHeaders(platformAdmin), ...(options.headers ?? {}) },
  });
}

export function fetchModelSettings(platformAdmin: boolean): Promise<ModelSettingsView> {
  return adminRequest<ModelSettingsView>('/model-settings', platformAdmin);
}

export async function fetchCredential(platformAdmin: boolean): Promise<CredentialView | null> {
  try {
    return await adminRequest<CredentialView>('/model-settings/credential', platformAdmin);
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) return null;
    throw error;
  }
}

export function saveCredential(
  platformAdmin: boolean,
  payload: { base_url: string; api_key: string },
): Promise<CredentialView> {
  return adminRequest<CredentialView>('/model-settings/credential', platformAdmin, {
    method: 'PUT',
    body: payload,
  });
}

export function revokeCredential(platformAdmin: boolean): Promise<Record<string, unknown>> {
  return adminRequest<Record<string, unknown>>('/model-settings/credential/revoke', platformAdmin, {
    method: 'POST',
    body: {},
  });
}

export function updateTierModel(
  platformAdmin: boolean,
  tier: 'chat' | 'reasoner',
  model: string,
): Promise<Record<string, unknown>> {
  return adminRequest(`/model-settings/tiers/${tier}`, platformAdmin, {
    method: 'PUT',
    body: { model },
  });
}

export function describeModelSettingsError(error: unknown): string {
  if (!(error instanceof ApiError)) {
    return '模型网关暂时不可用。请确认 llm-gateway 已启动，且当前账号是平台管理员。';
  }
  if (error.status === 401) {
    return '模型网关拒绝了当前登录令牌。请确认网关已接入平台管理员鉴权，前端不会改用演示令牌绕过。';
  }
  if (error.status === 403 || error.code === 'ADMIN_FORBIDDEN') {
    return '只有平台管理员可以查看和修改模型配置。';
  }
  if (error.status === 501 || error.code === 'AUTH_NOT_CONFIGURED') {
    return '模型网关尚未启用生产令牌校验，当前环境不能改配置。';
  }
  if (error.code === 'CREDENTIAL_VERIFY_FAILED') {
    return '新 Key 校验失败，仍使用原来的配置。请确认 Key 有效且未写入页面以外的地方。';
  }
  return error.traceId ? `${error.message}（追踪号 ${error.traceId}）` : error.message;
}
