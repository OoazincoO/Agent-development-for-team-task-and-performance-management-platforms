<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { formatApiError } from '@/api/errors';
import {
  approveDueChange,
  changeBlocked,
  fetchTask,
  fetchVisibleTasks,
  requestDueChange,
  transitTask,
} from '@/api/tasks';
import type { DueReasonType, TaskAction, TaskDetail, TaskSummary } from '@/api/types';
import AiSplitDialog from '@/components/ai/AiSplitDialog.vue';
import SafeMarkdown from '@/components/markdown/SafeMarkdown.vue';
import TaskEditorDialog from '@/components/board/TaskEditorDialog.vue';
import { DUE_REASONS } from '@/constants/dueReasons';
import { CLOSE_REASONS, PRIORITY_LABEL, STATUS_LABEL, closeReasonLabel } from '@/constants/task';
import { useAuthStore } from '@/stores/auth';
import { dueLabel, dueTone } from '@/utils/dueDate';
import { childProgressLabel, parentTitleLabel } from '@/utils/progress';

const props = defineProps<{ modelValue: boolean; taskId: string | null }>();
const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  changed: [task: TaskDetail];
}>();

const auth = useAuthStore();
const detail = ref<TaskDetail | null>(null);
const loading = ref(false);
const acting = ref(false);
const error = ref('');
const editorOpen = ref(false);
const splitOpen = ref(false);
const reason = ref('');
const closeReason = ref('');
const blockReason = ref('');
const dependencyId = ref('');
const visibleTasks = ref<TaskSummary[]>([]);
const dueDate = ref('');
const dueReasonType = ref<DueReasonType>('DELAY');
const dueReason = ref('');
const pendingChangeId = ref('');
const decisionReason = ref('');

const parentText = computed(() =>
  detail.value ? parentTitleLabel(detail.value.parentId, detail.value.parentTitle) : '',
);
const progressText = computed(() => childProgressLabel(detail.value?.childProgress));
const canEdit = computed(
  () => detail.value && detail.value.status !== 'DONE' && detail.value.status !== 'CLOSED',
);
const isLeader = computed(
  () =>
    !!auth.user &&
    (auth.user.roles.includes('DEPT_LEADER') ||
      auth.user.roles.includes('SUPER_ADMIN') ||
      auth.user.platformAdmin),
);

watch(
  () => [props.modelValue, props.taskId] as const,
  async ([open, taskId]) => {
    if (!open || !taskId) return;
    await reload(taskId);
  },
);

async function reload(taskId = props.taskId) {
  if (!taskId) return;
  loading.value = true;
  error.value = '';
  try {
    detail.value = await fetchTask(taskId);
    dueDate.value = detail.value.dueDate;
    visibleTasks.value = await fetchVisibleTasks().catch(() => []);
  } catch (err) {
    detail.value = null;
    error.value = formatApiError(err, '任务详情加载失败');
  } finally {
    loading.value = false;
  }
}

async function run(action: () => Promise<TaskDetail>, success: string) {
  acting.value = true;
  error.value = '';
  try {
    const updated = await action();
    detail.value = updated;
    emit('changed', updated);
    ElMessage.success(success);
  } catch (err) {
    error.value = formatApiError(err, '操作失败');
    if (detail.value) await reload(detail.value.id);
  } finally {
    acting.value = false;
  }
}

function transit(action: TaskAction) {
  if (!detail.value) return;
  if ((action === 'reject' || action === 'reopen') && !reason.value.trim()) {
    error.value = '请填写原因';
    return;
  }
  if (action === 'close' && !closeReason.value) {
    error.value = '请选择关闭原因';
    return;
  }
  void run(
    () =>
      transitTask(detail.value!.id, action, {
        version: detail.value!.version,
        reason: reason.value.trim() || undefined,
        closeReason: closeReason.value || undefined,
      }),
    '状态已更新',
  );
}

function toggleBlocked(blocked: boolean) {
  if (!detail.value) return;
  if (!blockReason.value.trim() || !dependencyId.value) {
    error.value = '设置或取消阻塞都需要原因和依赖任务';
    return;
  }
  void run(
    () =>
      changeBlocked(detail.value!.id, {
        version: detail.value!.version,
        blocked,
        reason: blockReason.value.trim(),
        dependencyTaskIds: [dependencyId.value],
      }),
    blocked ? '已设置阻塞' : '已取消阻塞',
  );
}

async function submitDueChange() {
  if (!detail.value || !dueDate.value) return;
  acting.value = true;
  error.value = '';
  try {
    const result = await requestDueChange(detail.value.id, {
      newDueDate: dueDate.value,
      reasonType: dueReasonType.value,
      reason: dueReason.value.trim() || undefined,
      version: detail.value.version,
    });
    pendingChangeId.value = result.status === 'PENDING' ? result.id : '';
    ElMessage.success(result.status === 'PENDING' ? '改期申请已提交' : '截止日期已更新');
    await reload(detail.value.id);
    emit('changed', detail.value!);
  } catch (err) {
    error.value = formatApiError(err, '改期失败');
  } finally {
    acting.value = false;
  }
}

async function decideDue(approved: boolean) {
  if (!pendingChangeId.value) {
    error.value = '请先填写改期申请编号，或由负责人提交申请后在此审批';
    return;
  }
  acting.value = true;
  error.value = '';
  try {
    await approveDueChange(pendingChangeId.value, {
      approved,
      reason: decisionReason.value.trim() || undefined,
    });
    pendingChangeId.value = '';
    ElMessage.success(approved ? '已批准改期' : '已驳回改期');
    if (detail.value) {
      await reload(detail.value.id);
      emit('changed', detail.value);
    }
  } catch (err) {
    error.value = formatApiError(err, '审批改期失败');
  } finally {
    acting.value = false;
  }
}

function onSaved(task: TaskDetail) {
  detail.value = task;
  emit('changed', task);
}
</script>

<template>
  <el-drawer
    :model-value="props.modelValue"
    :title="detail?.title || '任务详情'"
    size="520px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p v-if="loading">正在加载详情…</p>
    <el-alert v-else-if="error && !detail" :title="error" type="error" show-icon :closable="false" />
    <template v-else-if="detail">
      <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" class="block" />
      <el-descriptions :column="1" border>
        <el-descriptions-item label="状态">{{ STATUS_LABEL[detail.status] }}</el-descriptions-item>
        <el-descriptions-item label="优先级">{{ PRIORITY_LABEL[detail.priority] }}</el-descriptions-item>
        <el-descriptions-item label="负责人">{{ detail.assignee.name }}</el-descriptions-item>
        <el-descriptions-item label="创建人">{{ detail.creator.name }}</el-descriptions-item>
        <el-descriptions-item label="部门">{{ detail.deptName }}</el-descriptions-item>
        <el-descriptions-item label="截止日期">
          {{ dueLabel(detail.dueDate, dueTone(detail.dueDate, detail.status)) }}
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.parentId" label="父任务">{{ parentText }}</el-descriptions-item>
        <el-descriptions-item v-if="progressText" label="子任务进度">{{ progressText }}</el-descriptions-item>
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

      <div class="actions">
        <el-button v-if="canEdit" @click="editorOpen = true">编辑</el-button>
        <el-button v-if="canEdit && !detail.parentId" type="primary" plain @click="splitOpen = true">
          AI 任务拆解
        </el-button>
        <el-button v-if="detail.status === 'TODO'" :loading="acting" @click="transit('start')">开始</el-button>
        <el-button v-if="detail.status === 'IN_PROGRESS'" :loading="acting" @click="transit('submit')">
          提交验收
        </el-button>
        <el-button v-if="detail.status === 'PENDING_ACCEPT'" :loading="acting" @click="transit('accept')">
          验收通过
        </el-button>
        <el-button v-if="detail.status === 'DONE'" :loading="acting" @click="transit('reopen')">重新打开</el-button>
      </div>

      <div v-if="detail.status === 'PENDING_ACCEPT' || detail.status === 'DONE'" class="panel">
        <el-input v-model="reason" placeholder="驳回或重新打开时填写原因" />
        <el-button v-if="detail.status === 'PENDING_ACCEPT'" :loading="acting" @click="transit('reject')">
          驳回
        </el-button>
      </div>

      <div v-if="detail.status !== 'DONE' && detail.status !== 'CLOSED'" class="panel">
        <el-select v-model="closeReason" placeholder="关闭原因" style="width: 180px">
          <el-option v-for="item in CLOSE_REASONS" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
        <el-button :loading="acting" @click="transit('close')">关闭任务</el-button>
      </div>

      <div v-if="canEdit" class="panel">
        <el-input v-model="blockReason" placeholder="阻塞或取消阻塞的原因" />
        <el-select v-model="dependencyId" filterable placeholder="依赖任务" style="width: 100%">
          <el-option
            v-for="item in visibleTasks.filter((task) => task.id !== detail?.id)"
            :key="item.id"
            :label="item.title"
            :value="item.id"
          />
        </el-select>
        <div class="actions">
          <el-button :loading="acting" @click="toggleBlocked(true)">设置阻塞</el-button>
          <el-button :loading="acting" @click="toggleBlocked(false)">取消阻塞</el-button>
        </div>
      </div>

      <div v-if="canEdit" class="panel">
        <el-date-picker v-model="dueDate" type="date" value-format="YYYY-MM-DD" />
        <el-select v-model="dueReasonType" style="width: 160px">
          <el-option v-for="item in DUE_REASONS" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
        <el-input v-model="dueReason" placeholder="改期说明，可选" />
        <el-button :loading="acting" @click="submitDueChange">
          {{ isLeader ? '直接改期' : '申请改期' }}
        </el-button>
      </div>

      <div v-if="isLeader" class="panel">
        <el-input v-model="pendingChangeId" placeholder="待审批的改期申请编号" />
        <el-input v-model="decisionReason" placeholder="审批意见，可选" />
        <div class="actions">
          <el-button type="primary" :loading="acting" @click="decideDue(true)">批准改期</el-button>
          <el-button :loading="acting" @click="decideDue(false)">驳回改期</el-button>
        </div>
      </div>

      <h3 class="desc-title">描述</h3>
      <SafeMarkdown v-if="detail.description" :source="detail.description" />
      <p v-else class="muted">暂无描述</p>
    </template>

    <TaskEditorDialog v-model="editorOpen" :task="detail" @saved="onSaved" />
    <AiSplitDialog v-model="splitOpen" :task="detail" @adopted="detail && reload(detail.id)" />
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
.actions,
.panel {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}
.panel {
  flex-direction: column;
}
.block {
  margin-bottom: 12px;
}
</style>
