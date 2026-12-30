<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { formatApiError } from '@/api/errors';
import { createTask, fetchDirectoryUsers, updateTask } from '@/api/tasks';
import type { DirectoryUser, Priority, TaskDetail } from '@/api/types';
import { useAuthStore } from '@/stores/auth';

const props = defineProps<{
  modelValue: boolean;
  task: TaskDetail | null;
  parentId?: string | null;
}>();
const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  saved: [task: TaskDetail];
}>();

const auth = useAuthStore();
const saving = ref(false);
const users = ref<DirectoryUser[]>([]);
const error = ref('');
const form = reactive({
  title: '',
  description: '',
  priority: 'P2' as Priority,
  assigneeId: '',
  dueDate: '',
  estimateHours: undefined as number | undefined,
});

const title = computed(() => (props.task ? '编辑任务' : '新建任务'));

watch(
  () => props.modelValue,
  async (open) => {
    if (!open) return;
    error.value = '';
    form.title = props.task?.title ?? '';
    form.description = props.task?.description ?? '';
    form.priority = props.task?.priority ?? 'P2';
    form.assigneeId = props.task?.assignee.id ?? auth.user?.id ?? '';
    form.dueDate = props.task?.dueDate ?? '';
    form.estimateHours = undefined;
    try {
      users.value = await fetchDirectoryUsers();
    } catch {
      users.value = auth.user
        ? [
            {
              id: auth.user.id,
              name: auth.user.name,
              deptId: auth.user.deptId,
              status: auth.user.status,
              roles: auth.user.roles,
              platformAdmin: auth.user.platformAdmin,
            },
          ]
        : [];
    }
  },
);

async function submit() {
  if (!form.title.trim() || !form.assigneeId || !form.dueDate) {
    error.value = '请填写标题、负责人和截止日期';
    return;
  }
  saving.value = true;
  error.value = '';
  try {
    const payload = {
      title: form.title.trim(),
      description: form.description,
      priority: form.priority,
      assigneeId: form.assigneeId,
      dueDate: form.dueDate,
      parentId: props.task?.parentId ?? props.parentId ?? null,
      estimateHours: form.estimateHours ?? null,
      version: props.task?.version,
    };
    const saved = props.task ? await updateTask(props.task.id, payload) : await createTask(payload);
    emit('saved', saved);
    emit('update:modelValue', false);
    ElMessage.success(props.task ? '任务已更新' : '任务已创建');
  } catch (err) {
    error.value = formatApiError(err, '保存任务失败');
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <el-dialog
    :model-value="props.modelValue"
    :title="title"
    width="520px"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <el-form label-width="88px">
      <el-form-item label="标题">
        <el-input v-model="form.title" maxlength="200" />
      </el-form-item>
      <el-form-item label="描述">
        <el-input v-model="form.description" type="textarea" :rows="4" />
      </el-form-item>
      <el-form-item label="优先级">
        <el-select v-model="form.priority" style="width: 100%">
          <el-option label="P0 紧急" value="P0" />
          <el-option label="P1 高" value="P1" />
          <el-option label="P2 中" value="P2" />
          <el-option label="P3 低" value="P3" />
        </el-select>
      </el-form-item>
      <el-form-item label="负责人">
        <el-select v-model="form.assigneeId" filterable style="width: 100%">
          <el-option v-for="user in users" :key="user.id" :label="user.name" :value="user.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="截止日期">
        <el-date-picker v-model="form.dueDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
      </el-form-item>
      <el-form-item label="预估工时">
        <el-input-number v-model="form.estimateHours" :min="0.5" :step="0.5" />
      </el-form-item>
    </el-form>
    <p v-if="error" class="error">{{ error }}</p>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.error {
  color: #b42318;
  font-size: 13px;
}
</style>
