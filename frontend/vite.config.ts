import { fileURLToPath, URL } from 'node:url';
import vue from '@vitejs/plugin-vue';
import { defineConfig, loadEnv } from 'vite';
import { resolveTenantConfig } from './src/config/tenant.ts';
import { mockApiPlugin } from './mock/plugin.ts';

export default defineConfig(({ command, mode, isPreview }) => {
  const env = loadEnv(mode, process.cwd(), '');
  if (!process.env.VITEST && (command === 'serve' || command === 'build')) {
    resolveTenantConfig(env);
  }
  const useMock = command === 'serve' && !isPreview && env.VITE_USE_MOCK === 'true';
  const proxyTarget = env.API_PROXY_TARGET || 'http://localhost:8080';
  const aiProxyTarget = env.AI_PROXY_TARGET || 'http://localhost:8082';
  const gatewayProxyTarget = env.LLM_GATEWAY_PROXY_TARGET || 'http://localhost:8081';
  const proxy = {
    '/api/ai': {
      target: aiProxyTarget,
      changeOrigin: true,
    },
    '/admin': {
      target: gatewayProxyTarget,
      changeOrigin: true,
    },
    '/api': {
      target: proxyTarget,
      changeOrigin: true,
    },
  };

  return {
    plugins: [vue(), ...(useMock ? [mockApiPlugin()] : [])],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      port: 5173,
      ...(useMock ? {} : { proxy }),
    },
    preview: {
      port: 4173,
      proxy,
    },
  };
});
