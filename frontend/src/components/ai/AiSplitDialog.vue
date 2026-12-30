<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { formatApiError } from '@/api/errors';
import { confirmAiDraft, fetchAiCapabilities, fetchAiDraft, streamSplit, wrapAiUnavailable } from '@/api/ai';
import { createTask } from '@/api/tasks';
import type { AiDraftView, DecomposePayload, TaskDetail } from '@/api/types';

const props = defineProps<{ modelValue: boolean; task: TaskDetail | null }>();
const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  adopted: [];
}>();

const loading = ref(false);
const adopting = ref(false);
const error = ref('');
const hint = ref('');
const draft = ref<AiDraftView | null>(null);
const payload = computed(() => asDecompose(draft.value?.content));

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return;
    draft.value = null;
    error.value = '';
    hint.value = '';
  },
);

function asDecompose(value: unknown): DecomposePayload | null {
  if (!value || typeof value !== 'object') return null;
  const record = value as DecomposePayload;
  return Array.isArray(record.subtasks) ? record : null;
}

async function generate() {
  if (!props.task) return;
  loading.value = true;
  error.value = '';
  hint.value = '';
  try {
    const capabilities = await fetchAiCapabilities();
    if (capabilities.gatewayMode === 'mock' || capabilities.businessMode === 'mock') {
      hint.value = '当前 AI 助手仍在 mock 模式，结果仅供预览。切到 http 并配置模型密钥后才会调用真实模型。';
    }
    const streamed = await streamSplit(props.task.id);
    if (streamed.mode === 'SIMPLIFIED') {
      hint.value = `当前为简化模式（${streamed.degradeReason || 'MODEL_UNAVAILABLE'}）。模型密钥未配置或额度不足时会走规则模板。`;
    }
    draft.value = await fetchAiDraft(streamed.draftId);
  } catch (err) {
    error.value = formatApiError(wrapAiUnavailable(err), 'AI 任务拆解失败');
  } finally {
    loading.value = false;
  }
}

async function adopt() {
  if (!draft.value || !props.task || !payload.value) return;
  adopting.value = true;
  error.value = '';
  try {
    await confirmAiDraft(draft.value.id, draft.value.version, payload.value);
    ElMessage.success('已确认拆解并写入子任务');
    emit('adopted');
    emit('update:modelValue', false);
  } catch (err) {
    try {
      await createFallbackSubtasks();
      ElMessage.success('批量接口暂不可用，已按预览逐条创建子任务');
      emit('adopted');
      emit('update:modelValue', false);
    } catch (fallbackError) {
      error.value = `${formatApiError(wrapAiUnavailable(err), '确认落库失败')}；${formatApiError(fallbackError, '逐条创建也失败')}`;
    }
  } finally {
    adopting.value = false;
  }
}

async function createFallbackSubtasks() {
  if (!props.task || !payload.value) return;
  for (const item of payload.value.subtasks) {
    await createTask({
      title: item.title,
      description: item.description || item.acceptance,
      priority: item.priority,
      assigneeId: props.task.assignee.id,
      dueDate: props.task.dueDate,
      parentId: props.task.id,
      estimateHours: item.estimateHours,
    });
  }
}
</script>

<template>
  <el-dialog
    :model-value="props.modelValue"
    title="AI 任务拆解"
    width="640px"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p class="hint">先预览拆解结果，确认后才会写入子任务。接口不可用时会提示原因，不会绕过登录。</p>
    <el-alert v-if="hint" :title="hint" type="warning" show-icon :closable="false" />
    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <div v-if="payload" class="preview">
      <p v-if="payload.needMoreInfo">模型认为信息不足：{{ (payload.questions || []).join('；') }}</p>
      <el-table :data="payload.subtasks" size="small">
        <el-table-column prop="title" label="子任务" />
        <el-table-column prop="priority" label="优先级" width="80" />
        <el-table-column prop="estimateHours" label="估时" width="80" />
        <el-table-column prop="acceptance" label="验收" />
      </el-table>
      <p v-if="payload.notes" class="notes">{{ payload.notes }}</p>
    </div>
    <p v-else-if="!loading" class="muted">点击生成后会显示拆解预览。</p>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">关闭</el-button>
      <el-button :loading="loading" @click="generate">生成预览</el-button>
      <el-button type="primary" :disabled="!payload" :loading="adopting" @click="adopt">
        确认并创建子任务
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.hint,
.muted,
.notes {
  color: #667085;
  font-size: 13px;
}
.preview {
  margin-top: 12px;
}
</style>
