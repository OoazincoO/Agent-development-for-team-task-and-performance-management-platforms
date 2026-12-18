<script setup lang="ts">
import { VueDraggable } from 'vue-draggable-plus';
import type { KanbanDragEvent } from '@/composables/useKanbanDrag';
import type { TaskStatus, TaskSummary } from '@/api/types';
import { STATUS_LABEL } from '@/constants/task';
import TaskCard from './TaskCard.vue';

const props = defineProps<{
  status: TaskStatus;
  tasks: TaskSummary[];
  disabled: boolean;
}>();

const emit = defineEmits<{
  'update:tasks': [tasks: TaskSummary[]];
  dragStart: [];
  dragAdd: [event: KanbanDragEvent];
  dragEnd: [event: KanbanDragEvent];
  open: [taskId: string];
}>();

function onAdd(event: KanbanDragEvent) {
  emit('dragAdd', event);
}

function onEnd(event: KanbanDragEvent) {
  emit('dragEnd', event);
}
</script>

<template>
  <section class="column" :data-status="props.status">
    <header class="column-head">
      <h2>{{ STATUS_LABEL[props.status] }}</h2>
      <span class="count">{{ props.tasks.length }}</span>
    </header>
    <div class="column-body">
      <VueDraggable
        class="dropzone"
        :model-value="props.tasks"
        :group="{ name: 'kanban', pull: true, put: true }"
        :animation="180"
        :disabled="props.disabled"
        :empty-insert-threshold="48"
        :force-fallback="true"
        :fallback-on-body="true"
        ghost-class="card-ghost"
        :data-status="props.status"
        @update:model-value="emit('update:tasks', $event)"
        @start="emit('dragStart')"
        @add="onAdd"
        @end="onEnd"
      >
        <TaskCard
          v-for="task in props.tasks"
          :key="task.id"
          :task="task"
          @open="emit('open', task.id)"
        />
      </VueDraggable>
      <p v-if="props.tasks.length === 0" class="empty-hint">拖到这里</p>
    </div>
  </section>
</template>

<style scoped>
.column {
  min-width: 200px;
  display: flex;
  flex-direction: column;
  min-height: 420px;
  background: #eef1f4;
  border-radius: 12px;
  border-top: 3px solid var(--accent, #64748b);
}

.column[data-status='TODO'] {
  --accent: #64748b;
}
.column[data-status='IN_PROGRESS'] {
  --accent: #1d6f9a;
}
.column[data-status='PENDING_ACCEPT'] {
  --accent: #b54708;
}
.column[data-status='DONE'] {
  --accent: #0f6b66;
}
.column[data-status='CLOSED'] {
  --accent: #98a2b3;
}

.column-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 12px 8px;
}

.column-head h2 {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
}

.count {
  min-width: 22px;
  height: 22px;
  padding: 0 6px;
  border-radius: 999px;
  background: #fff;
  color: #475467;
  font-size: 12px;
  line-height: 22px;
  text-align: center;
}

.column-body {
  position: relative;
  flex: 1;
  display: flex;
}

.dropzone {
  flex: 1;
  min-height: 280px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 8px 12px;
}

.empty-hint {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  margin: 0;
  color: #98a2b3;
  font-size: 13px;
  pointer-events: none;
}
</style>
