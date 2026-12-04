<script setup lang="ts">
import { ref, watch } from 'vue';
import { ApiError } from '@/api/errors';
import { fetchTask } from '@/api/tasks';
import type { TaskDetail } from '@/api/types';
import SafeMarkdown from '@/components/markdown/SafeMarkdown.vue';
import { PRIORITY_LABEL, STATUS_LABEL, closeReasonLabel } from '@/constants/task';
import { dueLabel, dueTone } from '@/utils/dueDate';

const props = defineProps<{ modelValue: boolean; taskId: string | null }>();
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>();
const detail = ref<TaskDetail | null>(null);
const loading = ref(false);
const error = ref('');

watch(
  () => [props.modelValue, props.taskId] as const,
  async ([open, taskId]) => {
    if (!open || !taskId) return;
    loading.value = true;
    error.value = '';
    detail.value = null;
    try {
      detail.value = await fetchTask(taskId);
    } catch (err) {
      error.value = err instanceof ApiError ? err.message : '任务详情加载失败';
    } finally {
      loading.value = false;
    }
  },
);
</script>

<template>
  <el-drawer
    :model-value="props.modelValue"
    :title="detail?.title || '任务详情'"
    size="420px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p v-if="loading">正在加载详情…</p>
    <el-alert v-else-if="error" :title="error" type="error" show-icon :closable="false" />
    <template v-else-if="detail">
      <el-descriptions :column="1" border>
        <el-descriptions-item label="状态">{{ STATUS_LABEL[detail.status] }}</el-descriptions-item>
        <el-descriptions-item label="优先级">{{
          PRIORITY_LABEL[detail.priority]
        }}</el-descriptions-item>
        <el-descriptions-item label="负责人">{{ detail.assignee.name }}</el-descriptions-item>
        <el-descriptions-item label="创建人">{{ detail.creator.name }}</el-descriptions-item>
        <el-descriptions-item label="部门">{{ detail.deptName }}</el-descriptions-item>
        <el-descriptions-item label="截止日期">
          {{ dueLabel(detail.dueDate, dueTone(detail.dueDate, detail.status)) }}
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.parentTitle" label="父任务">
          {{ detail.parentTitle }}
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.blocked" label="阻塞原因">
          {{ detail.blockedReason || '未填写' }}
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.closeReason" label="关闭原因">
          {{ closeReasonLabel(detail.closeReason) }}
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.lastReason" label="最近原因">
          {{ detail.lastReason }}
        </el-descriptions-item>
      </el-descriptions>
      <h3 class="desc-title">描述</h3>
      <SafeMarkdown v-if="detail.description" :source="detail.description" />
      <p v-else class="muted">暂无描述</p>
    </template>
  </el-drawer>
</template>

<style scoped>
.desc-title {
  margin: 18px 0 8px;
  font-size: 14px;
}
.muted {
  color: #667085;
}
</style>
