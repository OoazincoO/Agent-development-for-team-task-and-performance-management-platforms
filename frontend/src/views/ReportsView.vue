<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { fetchAiCapabilities, fetchAiDraft, streamDailyDraft, wrapAiUnavailable } from '@/api/ai';
import { formatApiError } from '@/api/errors';
import { fetchReports, returnReport, reviewReport, saveReportDraft, submitReport } from '@/api/reports';
import type { DailyDraftPayload, ReportRecord } from '@/api/types';
import { isDailyDraftPayload, reportFromDailyDraft } from '@/utils/dailyDraft';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const loading = ref(false);
const saving = ref(false);
const error = ref('');
const hint = ref('');
const reports = ref<ReportRecord[]>([]);
const selectedId = ref<string | null>(null);
const preview = ref<DailyDraftPayload | null>(null);
const aiDraftId = ref('');
const today = shanghaiToday();

const form = reactive({
  reportDate: today,
  problems: '',
  tomorrowPlan: '',
  items: [{ taskId: '', content: '', hours: 1 }],
});

const selected = computed(() => reports.value.find((item) => item.id === selectedId.value) ?? null);
const mineToday = computed(
  () =>
    reports.value.find(
      (item) => item.userId === auth.user?.id && item.reportDate === form.reportDate,
    ) ?? null,
);
const canReview = computed(
  () =>
    !!auth.user &&
    (auth.user.roles.includes('DEPT_LEADER') ||
      auth.user.roles.includes('SUPER_ADMIN') ||
      auth.user.platformAdmin),
);
const editable = computed(() => {
  const current = mineToday.value;
  return !current || current.status === 'DRAFT' || current.status === 'RETURNED';
});

onMounted(() => {
  void load();
});

function shanghaiToday(): string {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(new Date());
}

async function load() {
  loading.value = true;
  error.value = '';
  try {
    const page = await fetchReports();
    reports.value = page.items;
    const current = mineToday.value;
    if (current) fillForm(current);
  } catch (err) {
    error.value = formatApiError(err, '日报列表加载失败');
  } finally {
    loading.value = false;
  }
}

function fillForm(report: ReportRecord) {
  form.reportDate = report.reportDate;
  form.problems = report.problems ?? '';
  form.tomorrowPlan = report.tomorrowPlan ?? '';
  form.items =
    report.items.length > 0
      ? report.items.map((item) => ({
          taskId: item.taskId ?? '',
          content: item.content,
          hours: Number(item.hours),
        }))
      : [{ taskId: '', content: '', hours: 1 }];
}

function addItem() {
  form.items.push({ taskId: '', content: '', hours: 1 });
}

async function saveDraft() {
  saving.value = true;
  error.value = '';
  try {
    const saved = await saveReportDraft({
      reportDate: form.reportDate,
      problems: form.problems,
      tomorrowPlan: form.tomorrowPlan,
      source: aiDraftId.value ? 'AI_DRAFT' : 'MANUAL',
      aiDraftId: aiDraftId.value || undefined,
      items: form.items
        .filter((item) => item.content.trim())
        .map((item) => ({
          taskId: item.taskId.trim() || null,
          content: item.content.trim(),
          hours: item.hours,
        })),
    });
    ElMessage.success('日报草稿已保存');
    await load();
    selectedId.value = saved.id;
  } catch (err) {
    error.value = formatApiError(err, '保存日报失败');
  } finally {
    saving.value = false;
  }
}

async function submitCurrent() {
  const current = mineToday.value;
  if (!current) {
    error.value = '请先保存草稿再提交';
    return;
  }
  saving.value = true;
  try {
    await submitReport(current.id);
    ElMessage.success('日报已提交');
    await load();
  } catch (err) {
    error.value = formatApiError(err, '提交日报失败');
  } finally {
    saving.value = false;
  }
}

async function generateDraft() {
  saving.value = true;
  error.value = '';
  hint.value = '';
  preview.value = null;
  try {
    const capabilities = await fetchAiCapabilities();
    if (capabilities.gatewayMode === 'mock' || capabilities.businessMode === 'mock') {
      hint.value = '当前 AI 助手仍在 mock 模式。未配置模型密钥或切到 http 前，结果可能来自演示数据。';
    }
    const streamed = await streamDailyDraft(form.reportDate);
    if (streamed.mode === 'SIMPLIFIED') {
      hint.value = `当前为简化模式（${streamed.degradeReason || 'MODEL_UNAVAILABLE'}）。模型密钥未配置时会提示并降级。`;
    }
    const draft = await fetchAiDraft(streamed.draftId);
    if (!isDailyDraftPayload(draft.content)) {
      throw new Error('日报草稿格式不正确');
    }
    preview.value = draft.content;
    aiDraftId.value = draft.id;
  } catch (err) {
    error.value = formatApiError(wrapAiUnavailable(err), 'AI 日报草稿生成失败');
  } finally {
    saving.value = false;
  }
}

function applyPreview() {
  if (!preview.value || !aiDraftId.value) return;
  const mapped = reportFromDailyDraft(form.reportDate, preview.value, aiDraftId.value);
  form.problems = mapped.problems ?? '';
  form.tomorrowPlan = mapped.tomorrowPlan ?? '';
  form.items = mapped.items.map((item) => ({
    taskId: item.taskId ?? '',
    content: item.content,
    hours: item.hours,
  }));
  ElMessage.success('已回填到日报表单，确认后请保存草稿');
}

async function savePreview() {
  applyPreview();
  await saveDraft();
}

async function review(comment: string) {
  if (!selected.value) return;
  saving.value = true;
  try {
    await reviewReport(selected.value.id, comment);
    ElMessage.success('已点评');
    await load();
  } catch (err) {
    error.value = formatApiError(err, '点评失败');
  } finally {
    saving.value = false;
  }
}

async function sendBack(reason: string) {
  if (!selected.value) return;
  saving.value = true;
  try {
    await returnReport(selected.value.id, reason);
    ElMessage.success('已退回');
    await load();
  } catch (err) {
    error.value = formatApiError(err, '退回失败');
  } finally {
    saving.value = false;
  }
}

const reviewComment = ref('');
const returnReason = ref('');

function onSelectReport(row: ReportRecord) {
  selectedId.value = row.id;
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <div>
        <h2>日报</h2>
        <p>员工可新建、编辑、提交当日日报并查看历史；主管可点评或退回。</p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" class="block" />
    <el-alert v-if="hint" :title="hint" type="warning" show-icon :closable="false" class="block" />

    <div class="layout">
      <el-card>
        <template #header>当日日报</template>
        <el-form label-width="88px">
          <el-form-item label="日期">
            <el-date-picker v-model="form.reportDate" type="date" value-format="YYYY-MM-DD" />
          </el-form-item>
          <el-form-item label="问题风险">
            <el-input v-model="form.problems" type="textarea" :rows="2" :disabled="!editable" />
          </el-form-item>
          <el-form-item label="明日计划">
            <el-input v-model="form.tomorrowPlan" type="textarea" :rows="2" :disabled="!editable" />
          </el-form-item>
        </el-form>
        <div v-for="(item, index) in form.items" :key="index" class="item-row">
          <el-input v-model="item.taskId" placeholder="任务编号，可选" :disabled="!editable" />
          <el-input v-model="item.content" placeholder="工作内容" :disabled="!editable" />
          <el-input-number v-model="item.hours" :min="0.5" :step="0.5" :disabled="!editable" />
        </div>
        <div class="actions">
          <el-button :disabled="!editable" @click="addItem">增加一条</el-button>
          <el-button :disabled="!editable" :loading="saving" @click="generateDraft">AI 生成日报草稿</el-button>
          <el-button :disabled="!editable" :loading="saving" type="primary" @click="saveDraft">保存草稿</el-button>
          <el-button :disabled="!editable" :loading="saving" @click="submitCurrent">提交</el-button>
        </div>
        <div v-if="preview" class="preview">
          <h3>AI 预览</h3>
          <p>{{ preview.summary }}</p>
          <ul>
            <li v-for="item in preview.done" :key="item.text">完成：{{ item.text }}</li>
            <li v-for="item in preview.blockers" :key="item.text">阻塞：{{ item.text }}</li>
          </ul>
          <el-button @click="applyPreview">回填到表单</el-button>
          <el-button type="primary" :loading="saving" @click="savePreview">回填并保存草稿</el-button>
        </div>
      </el-card>

      <el-card>
        <template #header>历史日报</template>
        <el-table :data="reports" size="small" @row-click="onSelectReport">
          <el-table-column prop="reportDate" label="日期" width="120" />
          <el-table-column prop="userId" label="用户" width="90" />
          <el-table-column prop="status" label="状态" width="110" />
          <el-table-column prop="hoursTotal" label="工时" width="80" />
        </el-table>
        <div v-if="selected" class="detail">
          <p>状态 {{ selected.status }} · 来源 {{ selected.source }}</p>
          <p v-if="selected.reviewComment">点评：{{ selected.reviewComment }}</p>
          <p v-if="selected.returnReason">退回原因：{{ selected.returnReason }}</p>
          <div v-if="canReview && selected.status === 'SUBMITTED'" class="panel">
            <el-input v-model="reviewComment" placeholder="点评内容" />
            <el-button :loading="saving" @click="review(reviewComment)">点评</el-button>
            <el-input v-model="returnReason" placeholder="退回原因" />
            <el-button :loading="saving" @click="sendBack(returnReason)">退回</el-button>
          </div>
        </div>
      </el-card>
    </div>
  </section>
</template>

<style scoped>
.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-end;
  margin-bottom: 16px;
}
.page-head h2 {
  margin: 0;
}
.page-head p,
.detail p {
  color: #667085;
}
.layout {
  display: grid;
  grid-template-columns: 1.2fr 1fr;
  gap: 16px;
}
.item-row,
.actions,
.panel {
  display: flex;
  gap: 8px;
  margin-top: 8px;
  flex-wrap: wrap;
}
.preview,
.detail,
.block {
  margin-top: 12px;
}
@media (max-width: 900px) {
  .layout {
    grid-template-columns: 1fr;
  }
}
</style>
