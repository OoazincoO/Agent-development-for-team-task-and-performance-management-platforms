<script setup lang="ts">
import { computed } from 'vue';
import type { TaskSummary } from '@/api/types';
import { PRIORITY_LABEL, STATUS_LABEL, priorityTagType } from '@/constants/task';
import { dueLabel, dueTone } from '@/utils/dueDate';
import { childProgressLabel } from '@/utils/progress';

const props = defineProps<{ task: TaskSummary }>();
const emit = defineEmits<{ open: [] }>();
const tone = computed(() => dueTone(props.task.dueDate, props.task.status));
const dueText = computed(() => dueLabel(props.task.dueDate, tone.value));
const progressText = computed(() => childProgressLabel(props.task.childProgress));
</script>

<template>
  <article
    class="task-card"
    role="button"
    tabindex="0"
    :data-task-id="task.id"
    @click="emit('open')"
    @keydown.enter.prevent="emit('open')"
  >
    <div class="task-card-tags">
      <el-tag size="small" :type="priorityTagType(task.priority)" effect="light">
        {{ PRIORITY_LABEL[task.priority] }}
      </el-tag>
      <el-tag v-if="task.blocked" size="small" type="danger" effect="plain">阻塞</el-tag>
      <el-tag v-if="task.parentId" size="small" type="info" effect="plain">子任务</el-tag>
    </div>
    <h3 class="task-card-title">{{ task.title }}</h3>
    <p class="task-card-meta">
      <span>负责人 {{ task.assignee.name }}</span>
      <span :class="['due', tone]">{{ dueText }}</span>
    </p>
    <p v-if="progressText" class="task-card-sub">{{ progressText }}</p>
    <span class="sr-only">当前状态 {{ STATUS_LABEL[task.status] }}</span>
  </article>
</template>

<style scoped>
.task-card {
  background: #fff;
  border: 1px solid #e6e9ee;
  border-radius: 10px;
  padding: 12px;
  cursor: grab;
  user-select: none;
  box-shadow: 0 1px 2px rgb(23 33 43 / 4%);
}

.task-card:focus-visible {
  outline: 2px solid #0f6b66;
  outline-offset: 2px;
}

.task-card-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.task-card-title {
  margin: 8px 0 0;
  font-size: 15px;
  line-height: 1.45;
  font-weight: 650;
}

.task-card-meta,
.task-card-sub {
  margin: 8px 0 0;
  display: flex;
  justify-content: space-between;
  gap: 8px;
  color: #667085;
  font-size: 12px;
  line-height: 1.4;
}

.due.overdue {
  color: #b42318;
  font-weight: 650;
}

.due.soon {
  color: #b54708;
  font-weight: 650;
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  border: 0;
}
</style>
