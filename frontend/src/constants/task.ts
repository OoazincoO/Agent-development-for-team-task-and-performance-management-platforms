import type { Priority, TaskAction, TaskStatus } from '@/api/types';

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

export const CLOSE_REASONS = [
  { value: 'REQUIREMENT_CANCELLED', label: '需求取消' },
  { value: 'DUPLICATE', label: '重复' },
  { value: 'INVALID', label: '无效' },
  { value: 'MERGED', label: '合并' },
  { value: 'ABANDONED', label: '放弃' },
] as const;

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
