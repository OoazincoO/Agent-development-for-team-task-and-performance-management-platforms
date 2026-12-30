<script setup lang="ts">
import { onMounted, ref } from 'vue';
import KanbanColumn from '@/components/board/KanbanColumn.vue';
import TaskDetailDrawer from '@/components/board/TaskDetailDrawer.vue';
import TaskEditorDialog from '@/components/board/TaskEditorDialog.vue';
import TransitionReasonDialog from '@/components/board/TransitionReasonDialog.vue';
import { useKanbanDrag } from '@/composables/useKanbanDrag';
import { useBoardStore } from '@/stores/board';

const board = useBoardStore();
const {
  saving,
  disabled,
  reasonVisible,
  reasonKind,
  onDragStart,
  onDragEnd,
  onDragAdd,
  confirmReason,
  cancelReason,
  openAllowed,
} = useKanbanDrag();
const drawerOpen = ref(false);
const selectedId = ref<string | null>(null);
const editorOpen = ref(false);

onMounted(() => {
  void board.load();
});

function openTask(taskId: string) {
  if (!openAllowed()) return;
  selectedId.value = taskId;
  drawerOpen.value = true;
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <div>
        <h2>任务看板</h2>
        <p>列表、详情、编辑、状态流转、阻塞和改期都走真实任务接口。不符合状态机的移动会失败并回滚。</p>
      </div>
      <div class="actions">
        <span v-if="saving" class="saving">正在更新状态…</span>
        <el-button @click="editorOpen = true">新建任务</el-button>
        <el-button :loading="board.loading" @click="board.load()">刷新</el-button>
      </div>
    </header>

    <div
      v-if="board.loading && board.columns.every((column) => column.tasks.length === 0)"
      class="state"
    >
      正在加载看板…
    </div>
    <div v-else-if="board.loadError" class="state">
      <p>{{ board.loadError }}</p>
      <el-button type="primary" @click="board.load()">重试</el-button>
    </div>
    <div v-else class="board-scroll">
      <KanbanColumn
        v-for="column in board.columns"
        :key="column.status"
        v-model:tasks="column.tasks"
        :status="column.status"
        :disabled="disabled"
        @drag-start="onDragStart"
        @drag-end="onDragEnd"
        @drag-add="onDragAdd(column.status, $event)"
        @open="openTask"
      />
    </div>

    <TaskDetailDrawer v-model="drawerOpen" :task-id="selectedId" @changed="board.load()" />
    <TaskEditorDialog v-model="editorOpen" :task="null" @saved="board.load()" />
    <TransitionReasonDialog
      v-model="reasonVisible"
      :kind="reasonKind"
      @confirm="confirmReason"
      @cancel="cancelReason"
    />
  </section>
</template>

<style scoped>
.page-head {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  align-items: flex-end;
  margin-bottom: 16px;
}
.page-head h2 {
  margin: 0;
  font-size: 22px;
}
.page-head p {
  margin: 6px 0 0;
  color: #667085;
}
.actions {
  display: flex;
  align-items: center;
  gap: 12px;
}
.saving {
  color: #0f6b66;
  font-size: 13px;
}
.board-scroll {
  display: grid;
  grid-template-columns: repeat(5, minmax(200px, 1fr));
  gap: 14px;
  overflow-x: auto;
  padding-bottom: 8px;
  align-items: stretch;
  user-select: none;
}
.state {
  padding: 32px 0;
  color: #475467;
}
@media (max-width: 800px) {
  .page-head {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
