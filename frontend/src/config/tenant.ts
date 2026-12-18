export interface TenantEnv {
  VITE_MULTI_TENANT?: string;
  VITE_DEFAULT_TENANT_CODE?: string;
}

export interface TenantConfig {
  multiTenant: boolean;
  defaultTenantCode: string;
}

export class TenantConfigError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'TenantConfigError';
  }
}

const MISSING_TENANT_MESSAGE =
  '单租户模式必须配置 VITE_DEFAULT_TENANT_CODE。请在环境变量中设置租户编码，或将 VITE_MULTI_TENANT 设为 true。';

export function resolveTenantConfig(env: TenantEnv): TenantConfig {
  const multiTenant = env.VITE_MULTI_TENANT === 'true';
  const defaultTenantCode = (env.VITE_DEFAULT_TENANT_CODE ?? '').trim();
  if (!multiTenant && defaultTenantCode.length === 0) {
    throw new TenantConfigError(MISSING_TENANT_MESSAGE);
  }
  return { multiTenant, defaultTenantCode };
}
