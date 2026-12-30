import { defineStore } from 'pinia';
import { ref } from 'vue';
import { formatApiError } from '@/api/errors';
import { fetchBoard } from '@/api/tasks';
import type { BoardColumn, TaskDetail, TaskSummary } from '@/api/types';
import { TASK_STATUSES } from '@/constants/task';

function emptyColumns(): BoardColumn[] {
  return TASK_STATUSES.map((status) => ({ status, tasks: [] }));
}

function summaryFromDetail(detail: TaskDetail): TaskSummary {
  return {
    id: detail.id,
    title: detail.title,
    status: detail.status,
    priority: detail.priority,
    assignee: detail.assignee,
    dueDate: detail.dueDate,
    blocked: detail.blocked,
    version: detail.version,
    parentId: detail.parentId,
    childProgress: detail.childProgress,
  };
}

export const useBoardStore = defineStore('board', () => {
  const columns = ref<BoardColumn[]>(emptyColumns());
  const loading = ref(false);
  const loadError = ref('');

  function setColumns(next: BoardColumn[]) {
    columns.value = next;
  }

  async function load() {
    loading.value = true;
    loadError.value = '';
    try {
      const board = await fetchBoard();
      setColumns(
        TASK_STATUSES.map((status) => ({
          status,
          tasks: board.columns.find((column) => column.status === status)?.tasks ?? [],
        })),
      );
    } catch (error) {
      loadError.value = formatApiError(error, '看板加载失败');
    } finally {
      loading.value = false;
    }
  }

  function applyUpdated(updated: TaskDetail) {
    let removed: TaskSummary | undefined;
    for (const column of columns.value) {
      const index = column.tasks.findIndex((item) => item.id === updated.id);
      if (index < 0) continue;
      const current = column.tasks[index];
      if (!current) continue;
      if (column.status !== updated.status) {
        column.tasks.splice(index, 1);
        removed = current;
      } else {
        column.tasks[index] = { ...current, ...summaryFromDetail(updated) };
      }
      break;
    }
    const target = columns.value.find((column) => column.status === updated.status);
    if (target && !target.tasks.some((item) => item.id === updated.id)) {
      target.tasks.unshift({
        ...(removed ?? summaryFromDetail(updated)),
        ...summaryFromDetail(updated),
      });
    }
  }

  return { columns, loading, loadError, load, setColumns, applyUpdated };
});
