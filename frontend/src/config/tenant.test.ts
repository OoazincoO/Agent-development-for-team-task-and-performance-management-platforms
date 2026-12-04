import { describe, expect, it } from 'vitest';
import { TenantConfigError, resolveTenantConfig } from './tenant';

describe('resolveTenantConfig', () => {
  it('hides the tenant field in single-tenant mode and keeps the configured code', () => {
    expect(
      resolveTenantConfig({
        VITE_MULTI_TENANT: 'false',
        VITE_DEFAULT_TENANT_CODE: 'demo',
      }),
    ).toEqual({ multiTenant: false, defaultTenantCode: 'demo' });
  });

  it('treats a missing multi-tenant flag as single-tenant', () => {
    expect(resolveTenantConfig({ VITE_DEFAULT_TENANT_CODE: ' acme ' })).toEqual({
      multiTenant: false,
      defaultTenantCode: 'acme',
    });
  });

  it('fails single-tenant mode when the default tenant code is missing', () => {
    expect(() => resolveTenantConfig({ VITE_MULTI_TENANT: 'false' })).toThrow(TenantConfigError);
    expect(() =>
      resolveTenantConfig({ VITE_MULTI_TENANT: 'false', VITE_DEFAULT_TENANT_CODE: '   ' }),
    ).toThrow(/VITE_DEFAULT_TENANT_CODE/);
  });

  it('shows the tenant field in multi-tenant mode and prefills the default when set', () => {
    expect(
      resolveTenantConfig({
        VITE_MULTI_TENANT: 'true',
        VITE_DEFAULT_TENANT_CODE: 'demo',
      }),
    ).toEqual({ multiTenant: true, defaultTenantCode: 'demo' });
  });

  it('allows multi-tenant mode without a default tenant code', () => {
    expect(resolveTenantConfig({ VITE_MULTI_TENANT: 'true' })).toEqual({
      multiTenant: true,
      defaultTenantCode: '',
    });
  });
});
