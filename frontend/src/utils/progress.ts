import type { ChildProgress } from '@/api/types';

export function childProgressLabel(progress: ChildProgress | null | undefined): string {
  if (!progress) return '';
  return `子任务 ${progress.done}/${progress.total}`;
}

export function parentTitleLabel(parentId: string | null, parentTitle: string | null): string {
  if (!parentId) return '';
  return parentTitle && parentTitle.trim() ? parentTitle : '父任务不在当前数据范围内';
}
