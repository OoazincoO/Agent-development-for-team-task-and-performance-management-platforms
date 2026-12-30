<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  describeModelSettingsError,
  fetchCredential,
  fetchModelSettings,
  revokeCredential,
  saveCredential,
  updateTierModel,
} from '@/api/modelSettings';
import type { CredentialView, ModelSettingsView } from '@/api/types';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const loading = ref(false);
const saving = ref(false);
const error = ref('');
const settings = ref<ModelSettingsView | null>(null);
const credential = ref<CredentialView | null>(null);
const apiKey = ref('');
const baseUrl = ref('');
const chatModel = ref('');
const reasonerModel = ref('');

const platformAdmin = computed(() => !!auth.user?.platformAdmin);
const allowlist = computed(() => settings.value?.base_url_allowlist ?? []);
const keyMask = computed(() => credential.value?.key_mask || '尚未配置');

onMounted(() => {
  void load();
});

async function load() {
  if (!platformAdmin.value) {
    error.value = '只有平台管理员可以查看模型配置。';
    return;
  }
  loading.value = true;
  error.value = '';
  try {
    settings.value = await fetchModelSettings(true);
    credential.value = await fetchCredential(true);
    baseUrl.value = credential.value?.base_url || allowlist.value[0] || '';
    chatModel.value = settings.value.tiers.chat?.model ?? '';
    reasonerModel.value = settings.value.tiers.reasoner?.model ?? '';
  } catch (err) {
    error.value = describeModelSettingsError(err);
  } finally {
    loading.value = false;
  }
}

async function saveKey() {
  if (!apiKey.value.trim()) {
    error.value = '请输入新的 API Key。保存后页面不会再显示明文。';
    return;
  }
  saving.value = true;
  error.value = '';
  try {
    credential.value = await saveCredential(true, {
      base_url: baseUrl.value,
      api_key: apiKey.value.trim(),
    });
    apiKey.value = '';
    ElMessage.success('API Key 已保存，页面只显示末 4 位');
    await load();
  } catch (err) {
    apiKey.value = '';
    error.value = describeModelSettingsError(err);
  } finally {
    saving.value = false;
  }
}

async function revoke() {
  await ElMessageBox.confirm('吊销后 AI 功能会降级为简化模式，且无法再查看旧 Key。', '确认吊销', {
    type: 'warning',
  });
  saving.value = true;
  try {
    await revokeCredential(true);
    ElMessage.success('已吊销平台默认 Key');
    await load();
  } catch (err) {
    error.value = describeModelSettingsError(err);
  } finally {
    saving.value = false;
  }
}

async function saveTier(tier: 'chat' | 'reasoner') {
  saving.value = true;
  error.value = '';
  try {
    await updateTierModel(true, tier, tier === 'chat' ? chatModel.value : reasonerModel.value);
    ElMessage.success('模型映射已更新');
    await load();
  } catch (err) {
    error.value = describeModelSettingsError(err);
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <div>
        <h2>模型配置</h2>
        <p>仅平台管理员可查看。提交后只显示 Key 末 4 位，页面和代码都不保存明文。</p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>
    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <el-card v-if="settings" class="block">
      <p>配置版本 {{ settings.model_config_version }} · 调用模式 {{ settings.call_mode }}</p>
      <p>当前 Key：{{ keyMask }} · 状态 {{ credential?.status || '未配置' }}</p>
      <el-form label-width="120px">
        <el-form-item label="接口地址">
          <el-select v-model="baseUrl" style="width: 360px">
            <el-option v-for="item in allowlist" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="DeepSeek Key">
          <el-input
            v-model="apiKey"
            type="password"
            show-password
            autocomplete="off"
            placeholder="只在本次提交时发送，不会回显"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" @click="saveKey">保存 Key</el-button>
          <el-button :disabled="!credential" :loading="saving" @click="revoke">吊销 Key</el-button>
        </el-form-item>
        <el-form-item label="对话模型">
          <el-input v-model="chatModel" style="width: 240px" />
          <el-button :loading="saving" @click="saveTier('chat')">更新对话模型</el-button>
        </el-form-item>
        <el-form-item label="推理模型">
          <el-input v-model="reasonerModel" style="width: 240px" />
          <el-button :loading="saving" @click="saveTier('reasoner')">更新推理模型</el-button>
        </el-form-item>
      </el-form>
    </el-card>
  </section>
</template>

<style scoped>
.page-head {
  display: flex;
  justify-content: space-between;
  margin-bottom: 16px;
}
.page-head h2 {
  margin: 0;
}
.page-head p,
.block p {
  color: #667085;
}
.block {
  margin-top: 16px;
}
</style>
