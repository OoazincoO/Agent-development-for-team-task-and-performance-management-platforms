<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import { roleLabel } from '@/utils/role';

const auth = useAuthStore();
const router = useRouter();
const leaving = ref(false);
const summary = computed(() => {
  const current = auth.user;
  if (!current) return '';
  return `${current.name} · ${roleLabel(current.roles)}`;
});

async function logout() {
  leaving.value = true;
  try {
    await auth.logout();
    await router.push('/login');
  } finally {
    leaving.value = false;
  }
}
</script>

<template>
  <header class="header">
    <h1>团队任务与效能管理平台</h1>
    <div class="session">
      <span v-if="summary">{{ summary }}</span>
      <el-button :loading="leaving" @click="logout">退出登录</el-button>
    </div>
  </header>
</template>

<style scoped>
.header {
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 20px;
  background: #fff;
  border-bottom: 1px solid #e6e9ee;
}
.header h1 {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
}
.session {
  display: flex;
  align-items: center;
  gap: 12px;
  color: #475467;
  font-size: 13px;
}
@media (max-width: 800px) {
  .header {
    height: auto;
    padding: 12px 16px;
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>
