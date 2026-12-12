import type { Priority, TaskAction, TaskStatus } from '@/api/types';
import { CLOSE_REASONS } from '@/constants/closeReasons';

export { CLOSE_REASONS };

export const TASK_STATUSES = [
  'TODO',
  'IN_PROGRESS',
  'PENDING_ACCEPT',
  'DONE',
  'CLOSED',
] as const satisfies readonly TaskStatus[];

export const STATUS_LABEL: Record<TaskStatus, string> = {
  TODO: '待开始',
  IN_PROGRESS: '进行中',
  PENDING_ACCEPT: '待验收',
  DONE: '已完成',
  CLOSED: '已关闭',
};

export const PRIORITY_LABEL: Record<Priority, string> = {
  P0: 'P0 紧急',
  P1: 'P1 高',
  P2: 'P2 中',
  P3: 'P3 低',
};

const ACTION_BY_MOVE: Record<string, TaskAction> = {
  'TODO>IN_PROGRESS': 'start',
  'IN_PROGRESS>PENDING_ACCEPT': 'submit',
  'PENDING_ACCEPT>DONE': 'accept',
  'PENDING_ACCEPT>IN_PROGRESS': 'reject',
  'DONE>IN_PROGRESS': 'reopen',
  'TODO>CLOSED': 'close',
  'IN_PROGRESS>CLOSED': 'close',
  'PENDING_ACCEPT>CLOSED': 'close',
};

export function actionForTransition(from: TaskStatus, to: TaskStatus): TaskAction | null {
  return ACTION_BY_MOVE[`${from}>${to}`] ?? null;
}

export function illegalTransitionMessage(from: TaskStatus, to: TaskStatus): string | null {
  if (actionForTransition(from, to)) return null;
  if (from === 'DONE' && to === 'CLOSED') return '已完成的任务不能关闭';
  if (from === 'CLOSED') return '已关闭的任务不能再迁移';
  return `不能从「${STATUS_LABEL[from]}」直接进入「${STATUS_LABEL[to]}」`;
}

export function closeReasonLabel(value: string | null): string {
  if (!value) return '';
  return CLOSE_REASONS.find((item) => item.value === value)?.label ?? value;
}

export function priorityTagType(priority: Priority): 'danger' | 'warning' | 'primary' | 'info' {
  if (priority === 'P0') return 'danger';
  if (priority === 'P1') return 'warning';
  if (priority === 'P2') return 'primary';
  return 'info';
}
