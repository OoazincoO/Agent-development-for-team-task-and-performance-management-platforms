import type { TaskStatus } from '@/api/types';

const DAY = 24 * 60 * 60 * 1000;

export type DueTone = 'overdue' | 'soon' | 'normal';

export function dueTone(dueDate: string, status: TaskStatus): DueTone {
  if (status === 'DONE' || status === 'CLOSED') return 'normal';
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  const due = new Date(`${dueDate}T00:00:00`);
  const diff = due.getTime() - today.getTime();
  if (Number.isNaN(diff)) return 'normal';
  if (diff < 0) return 'overdue';
  if (diff <= 3 * DAY) return 'soon';
  return 'normal';
}

export function dueLabel(dueDate: string, tone: DueTone): string {
  if (tone === 'overdue') return `截止 ${dueDate} · 逾期`;
  if (tone === 'soon') return `截止 ${dueDate} · 即将到期`;
  return `截止 ${dueDate}`;
}
