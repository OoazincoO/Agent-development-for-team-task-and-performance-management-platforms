import { createPinia } from 'pinia';
import { createApp } from 'vue';
import ElementPlus from 'element-plus';
import zhCn from 'element-plus/es/locale/lang/zh-cn';
import { configureHttp } from '@/api/http';
import App from '@/App.vue';
import router from '@/router';
import { useAuthStore } from '@/stores/auth';
import 'element-plus/dist/index.css';
import '@/styles/global.css';

const app = createApp(App);
const pinia = createPinia();
app.use(pinia);
app.use(router);
configureHttp({
  getAccessToken: () => useAuthStore().accessToken,
  getAccessExpiresAt: () => useAuthStore().accessExpiresAt,
  refresh: () => useAuthStore().tryRefresh(),
  onUnauthorized: () => {
    const auth = useAuthStore();
    auth.clearSession();
    const current = router.currentRoute.value;
    if (current.path !== '/login') {
      void router.push({ path: '/login', query: { redirect: current.fullPath } });
    }
  },
});
app.use(ElementPlus, { locale: zhCn });
app.mount('#app');
