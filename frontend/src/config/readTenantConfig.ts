import { resolveTenantConfig, type TenantConfig } from './tenant';

export function readTenantConfig(): TenantConfig {
  return resolveTenantConfig({
    VITE_MULTI_TENANT: import.meta.env.VITE_MULTI_TENANT,
    VITE_DEFAULT_TENANT_CODE: import.meta.env.VITE_DEFAULT_TENANT_CODE,
  });
}
