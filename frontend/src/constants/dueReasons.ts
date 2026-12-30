import type { DueReasonType } from '@/api/types';

export const DUE_REASONS: Array<{ value: DueReasonType; label: string }> = [
  { value: 'REQUIREMENT_CHANGE', label: '需求变更' },
  { value: 'DELAY', label: '进度延误' },
  { value: 'DEPENDENCY_BLOCKED', label: '依赖阻塞' },
  { value: 'UNDERESTIMATED', label: '估算不足' },
  { value: 'OTHER', label: '其他' },
];
