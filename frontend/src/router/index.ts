import { createRouter, createWebHistory } from 'vue-router';
import { safeInternalPath } from './redirect';
import { readCsrfToken } from '@/api/csrf';
import { useAuthStore } from '@/stores/auth';

let restoreAttempted = false;

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/LoginView.vue'),
      meta: { public: true, title: '登录' },
    },
    {
      path: '/',
      component: () => import('@/components/layout/AppLayout.vue'),
      children: [
        { path: '', redirect: '/board' },
        {
          path: 'board',
          name: 'board',
          component: () => import('@/views/BoardView.vue'),
          meta: { title: '任务看板' },
        },
        {
          path: 'reports',
          name: 'reports',
          component: () => import('@/views/ReportsView.vue'),
          meta: { title: '日报' },
        },
        {
          path: 'settings/models',
          name: 'model-settings',
          component: () => import('@/views/ModelSettingsView.vue'),
          meta: { title: '模型配置', platformAdmin: true },
        },
      ],
    },
    { path: '/:pathMatch(.*)*', redirect: '/board' },
  ],
});

router.beforeEach(async (to) => {
  const auth = useAuthStore();
  if (!auth.accessToken && !restoreAttempted && readCsrfToken()) {
    restoreAttempted = true;
    await auth.tryRefresh();
  }
  if (to.meta.public) {
    if (to.path === '/login' && auth.accessToken) return safeInternalPath(to.query.redirect);
    return true;
  }
  if (!auth.accessToken) return { path: '/login', query: { redirect: to.fullPath } };
  if (to.meta.platformAdmin && !auth.user?.platformAdmin) return '/board';
  return true;
});

router.afterEach((to) => {
  const page = typeof to.meta.title === 'string' ? to.meta.title : '';
  document.title = page ? `${page} · 团队任务与效能管理平台` : '团队任务与效能管理平台';
});

export default router;
