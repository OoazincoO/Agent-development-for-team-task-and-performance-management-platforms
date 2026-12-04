<script setup lang="ts">
import { Lock, Message, OfficeBuilding } from '@element-plus/icons-vue';
import type { FormInstance, FormRules } from 'element-plus';
import { reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { fetchCaptcha } from '@/api/auth';
import { ApiError } from '@/api/errors';
import { readTenantConfig } from '@/config/readTenantConfig';
import type { TenantConfig } from '@/config/tenant';
import { safeInternalPath } from '@/router/redirect';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const formRef = ref<FormInstance>();
const submitting = ref(false);
const error = ref('');
const captchaId = ref('');
const captchaUrl = ref('');

let tenantConfig: TenantConfig | null = null;
let configError = '';
try {
  tenantConfig = readTenantConfig();
} catch (err) {
  configError = err instanceof Error ? err.message : '租户配置无效';
}

const showTenantField = tenantConfig?.multiTenant === true;
const form = reactive({
  tenantCode: tenantConfig?.defaultTenantCode ?? '',
  email: '',
  password: '',
  captchaCode: '',
});

const rules: FormRules = {
  ...(showTenantField
    ? { tenantCode: [{ required: true, message: '请输入租户编码', trigger: 'blur' }] }
    : {}),
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '邮箱格式不正确', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 8, max: 72, message: '密码长度必须在 8 到 72 之间', trigger: 'blur' },
  ],
};

async function loadCaptcha() {
  const captcha = await fetchCaptcha();
  captchaId.value = captcha.captchaId;
  captchaUrl.value = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(captcha.imageSvg)}`;
}

async function submit() {
  const valid = await formRef.value?.validate().catch(() => false);
  if (!valid) return;
  submitting.value = true;
  error.value = '';
  try {
    const tenantCode = showTenantField
      ? form.tenantCode.trim()
      : (tenantConfig?.defaultTenantCode ?? '');
    if (!tenantCode) {
      error.value = '未配置租户编码，无法登录';
      return;
    }
    await auth.login({
      tenantCode,
      email: form.email.trim(),
      password: form.password,
      captchaId: captchaId.value || undefined,
      captchaCode: form.captchaCode.trim() || undefined,
    });
    await router.push(safeInternalPath(route.query.redirect));
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '登录失败';
    if (err instanceof ApiError && err.code === 'CAPTCHA_REQUIRED') await loadCaptcha();
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="login">
    <section class="hero">
      <p class="eyebrow">本地原型</p>
      <h1>团队任务与效能管理平台</h1>
      <p class="lead">登录后查看按状态分列的任务看板，并试用拖拽换列。</p>
    </section>
    <section class="panel">
      <h2>登录</h2>
      <p class="panel-lead">
        {{
          showTenantField
            ? '填写租户编码、邮箱和密码。这里不会连接真实后端。'
            : '填写邮箱和密码。租户编码由部署配置填入，这里不会连接真实后端。'
        }}
      </p>
      <el-alert
        v-if="configError || error"
        class="alert"
        :title="configError || error"
        type="error"
        show-icon
        :closable="false"
      />
      <el-form
        v-if="!configError"
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        @submit.prevent="submit"
      >
        <el-form-item v-if="showTenantField" label="租户编码" prop="tenantCode">
          <el-input v-model="form.tenantCode" autocomplete="organization" placeholder="租户编码">
            <template #prefix>
              <el-icon><OfficeBuilding /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item label="邮箱" prop="email">
          <el-input v-model="form.email" autocomplete="username" placeholder="employee@example.com">
            <template #prefix>
              <el-icon><Message /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="demo-pass"
          >
            <template #prefix>
              <el-icon><Lock /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item v-if="captchaUrl" label="验证码">
          <div class="captcha-row">
            <img :src="captchaUrl" alt="验证码" />
            <el-input v-model="form.captchaCode" placeholder="图中的字符" />
          </div>
        </el-form-item>
        <el-button type="primary" class="submit" native-type="submit" :loading="submitting">
          登录
        </el-button>
      </el-form>
      <div class="demo">
        <strong>演示账号</strong>
        <p>员工：employee@example.com / demo-pass</p>
        <p>主管：leader@example.com / demo-pass</p>
      </div>
    </section>
  </div>
</template>

<style scoped>
.login {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(280px, 1.1fr) minmax(320px, 480px);
  background: #f3f4f6;
}
.hero {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 48px;
  background: #17212b;
  color: #f8fafc;
}
.eyebrow {
  margin: 0 0 12px;
  color: #8ed0cb;
  letter-spacing: 0.08em;
  font-size: 12px;
}
.hero h1 {
  margin: 0;
  font-size: 36px;
  line-height: 1.25;
  max-width: 12em;
}
.lead {
  margin: 16px 0 0;
  max-width: 28em;
  color: #d0d5dd;
  line-height: 1.6;
}
.panel {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 40px 36px;
  background: #fff;
}
.panel h2 {
  margin: 0;
  font-size: 24px;
}
.panel-lead {
  margin: 8px 0 20px;
  color: #667085;
}
.alert {
  margin-bottom: 16px;
}
.submit,
.captcha-row {
  width: 100%;
}
.captcha-row {
  display: flex;
  gap: 8px;
  align-items: center;
}
.captcha-row img {
  height: 40px;
  border-radius: 6px;
}
.demo {
  margin-top: 24px;
  padding: 12px 14px;
  border: 1px dashed #d0d5dd;
  border-radius: 10px;
  background: #f8fafc;
  color: #475467;
  font-size: 13px;
}
.demo strong {
  display: block;
  margin-bottom: 6px;
  color: #1c2430;
}
.demo p {
  margin: 0;
  line-height: 1.7;
}
@media (max-width: 800px) {
  .login {
    grid-template-columns: 1fr;
  }
  .hero {
    min-height: 180px;
    padding: 28px 20px;
  }
  .hero h1 {
    font-size: 28px;
  }
  .panel {
    padding: 24px 20px 40px;
  }
}
</style>
