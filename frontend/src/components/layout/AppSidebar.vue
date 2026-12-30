<script setup lang="ts">
import { computed } from 'vue';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const showModels = computed(() => !!auth.user?.platformAdmin);
</script>

<template>
  <aside class="sidebar">
    <div class="brand">
      <span class="mark" aria-hidden="true"></span>
      <div>
        <strong>任务平台</strong>
        <p>效能管理</p>
      </div>
    </div>
    <nav class="nav" aria-label="主导航">
      <router-link to="/board">任务看板</router-link>
      <router-link to="/reports">日报</router-link>
      <router-link v-if="showModels" to="/settings/models">模型配置</router-link>
    </nav>
  </aside>
</template>

<style scoped>
.sidebar {
  width: 220px;
  flex: none;
  background: #17212b;
  color: #f8fafc;
  display: flex;
  flex-direction: column;
  min-height: 100vh;
}
.brand {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 18px 16px 12px;
}
.brand strong {
  display: block;
  font-size: 15px;
}
.brand p {
  margin: 2px 0 0;
  color: #98a2b3;
  font-size: 12px;
}
.mark {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: #0f6b66;
  box-shadow: inset 0 -8px 0 #167f78;
}
.nav {
  display: flex;
  flex-direction: column;
  padding: 8px;
  gap: 4px;
}
.nav a {
  color: #e4e7ec;
  text-decoration: none;
  padding: 10px 12px;
  border-radius: 8px;
}
.nav a.router-link-active {
  background: #243140;
  color: #fff;
}
@media (max-width: 800px) {
  .sidebar {
    width: 100%;
    min-height: auto;
  }
  .nav {
    flex-direction: row;
  }
}
</style>
