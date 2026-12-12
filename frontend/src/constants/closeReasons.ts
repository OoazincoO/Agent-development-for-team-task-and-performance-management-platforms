export const CLOSE_REASONS = [
  { value: 'CANCELLED', label: '需求取消' },
  { value: 'DUPLICATE', label: '重复' },
  { value: 'INVALID', label: '无效' },
  { value: 'MERGED', label: '已合并' },
  { value: 'ABANDONED', label: '放弃' },
] as const;

export type CloseReason = (typeof CLOSE_REASONS)[number]['value'];

export const CLOSE_REASON_CODES: ReadonlySet<string> = new Set(
  CLOSE_REASONS.map((item) => item.value),
);
