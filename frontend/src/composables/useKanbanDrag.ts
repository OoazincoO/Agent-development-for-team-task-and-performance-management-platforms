import { ElMessage } from 'element-plus';
import { computed, ref } from 'vue';
import { ApiError } from '@/api/errors';
import { transitTask } from '@/api/tasks';
import type { BoardColumn, TaskStatus, TaskSummary } from '@/api/types';
import { actionForTransition } from '@/constants/task';
import { useAuthStore } from '@/stores/auth';
import { useBoardStore } from '@/stores/board';

export interface KanbanDragEvent {
  from: HTMLElement;
  to: HTMLElement;
  item: HTMLElement;
  oldIndex?: number;
  newIndex?: number;
  data?: TaskSummary;
}

export type ReasonKind = 'reject' | 'reopen' | 'close';

function cloneColumns(columns: BoardColumn[]): BoardColumn[] {
  return columns.map((column) => ({
    status: column.status,
    tasks: column.tasks.map((task) => ({
      ...task,
      assignee: { ...task.assignee },
      childProgress: task.childProgress ? { ...task.childProgress } : null,
    })),
  }));
}

function findInSnapshot(snapshot: BoardColumn[], taskId: string): TaskSummary | undefined {
  for (const column of snapshot) {
    const found = column.tasks.find((task) => task.id === taskId);
    if (found) return found;
  }
  return undefined;
}

export function useKanbanDrag() {
  const board = useBoardStore();
  const auth = useAuthStore();
  const saving = ref(false);
  const locked = ref(false);
  const dragging = ref(false);
  const reasonVisible = ref(false);
  const reasonKind = ref<ReasonKind>('reject');
  let snapshot: BoardColumn[] | null = null;
  let reasonSettle: ((value: string | null) => void) | null = null;

  const disabled = computed(() => locked.value);

  function onDragStart() {
    dragging.value = true;
    snapshot = cloneColumns(board.columns);
  }

  function onDragEnd() {
    window.setTimeout(() => {
      dragging.value = false;
    }, 120);
  }

  function askReason(kind: ReasonKind): Promise<string | null> {
    reasonKind.value = kind;
    reasonVisible.value = true;
    return new Promise((resolve) => {
      reasonSettle = resolve;
    });
  }

  function settleReason(value: string | null) {
    reasonVisible.value = false;
    const settle = reasonSettle;
    reasonSettle = null;
    settle?.(value);
  }

  async function rollback(message: string, level: 'error' | 'info') {
    if (snapshot) {
      board.setColumns(snapshot);
      snapshot = null;
    }
    if (level === 'error') ElMessage.error(message);
    else ElMessage.info(message);
  }

  function findLive(taskId: string): TaskSummary | undefined {
    for (const column of board.columns) {
      const found = column.tasks.find((task) => task.id === taskId);
      if (found) return found;
    }
    return undefined;
  }

  function moveTask(task: TaskSummary, toStatus: TaskStatus, index?: number) {
    for (const column of board.columns) {
      const current = column.tasks.findIndex((item) => item.id === task.id);
      if (current >= 0) column.tasks.splice(current, 1);
    }
    const target = board.columns.find((column) => column.status === toStatus);
    if (!target) return;
    const at =
      index == null || index < 0 || index > target.tasks.length ? target.tasks.length : index;
    target.tasks.splice(at, 0, task);
  }

  async function onDragAdd(toStatus: TaskStatus, event: KanbanDragEvent) {
    const taskId = event.data?.id ?? event.item.dataset.taskId;
    const source = taskId && snapshot ? findInSnapshot(snapshot, taskId) : event.data;
    if (!taskId || !source) {
      await rollback('没能识别被拖拽的任务，已回滚', 'error');
      return;
    }
    if (source.status === toStatus) {
      snapshot = null;
      return;
    }

    moveTask(findLive(taskId) ?? source, toStatus, event.newIndex);
    const action = actionForTransition(source.status, toStatus);
    const roles = auth.user?.roles ?? [];
    const leader = roles.includes('DEPT_LEADER') || roles.includes('SUPER_ADMIN');
    let reason: string | undefined;
    let closeReason: string | undefined;

    locked.value = true;
    try {
      if (action === 'reject' || action === 'reopen' || (action === 'close' && leader)) {
        const answer = await askReason(action);
        if (!answer) {
          await rollback('已取消本次移动', 'info');
          return;
        }
        if (action === 'close') closeReason = answer;
        else reason = answer;
      }
      saving.value = true;
      const updated = await transitTask(source.id, action ?? 'unsupported', {
        version: source.version,
        toStatus,
        reason,
        closeReason,
      });
      board.applyUpdated(updated);
      snapshot = null;
    } catch (error) {
      const message = error instanceof ApiError ? error.message : '状态更新失败，已回滚';
      await rollback(message, 'error');
    } finally {
      saving.value = false;
      locked.value = false;
    }
  }

  function openAllowed() {
    return !dragging.value;
  }

  return {
    saving,
    disabled,
    reasonVisible,
    reasonKind,
    onDragStart,
    onDragEnd,
    onDragAdd,
    confirmReason: (value: string) => settleReason(value),
    cancelReason: () => settleReason(null),
    openAllowed,
  };
}
