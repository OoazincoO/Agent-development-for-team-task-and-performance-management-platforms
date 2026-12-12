<script setup lang="ts">
import { Lock, Message, OfficeBuilding } from '@element-plus/icons-vue';
import type { FormInstance, FormRules } from 'element-plus';
import { defineAsyncComponent, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { fetchCaptcha } from '@/api/auth';
import { ApiError, formatApiError } from '@/api/errors';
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
const needsOtp = ref(false);
const captchaId = ref('');
const captchaUrl = ref('');
const MockAccountHint =
  import.meta.env.VITE_USE_MOCK === 'true'
    ? defineAsyncComponent(() => import('./MockAccountHint.vue'))
    : null;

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
  otp: '',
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

function loginErrorMessage(err: unknown): string {
  if (err instanceof ApiError && err.code === 'TOTP_REUSED') {
    return formatApiError(
      new ApiError('验证码已使用，请等下一个验证码', err.status, err.code, err.traceId, err.details),
      '登录失败',
    );
  }
  return formatApiError(err, '登录失败');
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
      otp: needsOtp.value ? form.otp.trim() : undefined,
    });
    await router.push(safeInternalPath(route.query.redirect));
  } catch (err) {
    error.value = loginErrorMessage(err);
    if (err instanceof ApiError) {
      if (err.code === 'TOTP_REQUIRED') needsOtp.value = true;
      if (err.code === 'TOTP_INVALID') {
        needsOtp.value = true;
        form.otp = '';
      }
      if (err.code === 'TOTP_REUSED') {
        needsOtp.value = true;
        form.otp = '';
      }
      const captchaRequired = err.details.some((detail) => detail.field === 'captchaRequired');
      if (err.code === 'CAPTCHA_REQUIRED' || err.code === 'CAPTCHA_INVALID' || captchaRequired) {
        await loadCaptcha();
      }
    }
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="login">
    <section class="hero">
      <p class="eyebrow">任务与效能</p>
      <h1>团队任务与效能管理平台</h1>
      <p class="lead">使用邮箱和密码登录，进入任务看板。</p>
    </section>
    <section class="panel">
      <h2>登录</h2>
      <p class="panel-lead">
        {{ showTenantField ? '填写租户编码、邮箱和密码。' : '填写邮箱和密码。' }}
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
          <el-input v-model="form.email" autocomplete="username" placeholder="工作邮箱">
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
            placeholder="密码"
          >
            <template #prefix>
              <el-icon><Lock /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item v-if="needsOtp" label="动态验证码">
          <el-input
            v-model="form.otp"
            maxlength="6"
            inputmode="numeric"
            autocomplete="one-time-code"
            placeholder="6 位数字"
          />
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
      <component :is="MockAccountHint" v-if="MockAccountHint" />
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
