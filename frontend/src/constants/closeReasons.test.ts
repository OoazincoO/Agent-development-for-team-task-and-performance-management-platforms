import { describe, expect, it } from 'vitest';
import { CLOSE_REASONS } from './closeReasons';
import { illegalTransitionMessage } from './task';

describe('close reasons', () => {
  it('uses the five task-api codes', () => {
    expect(CLOSE_REASONS.map((item) => item.value)).toEqual([
      'CANCELLED',
      'DUPLICATE',
      'INVALID',
      'MERGED',
      'ABANDONED',
    ]);
    expect(CLOSE_REASONS.map((item) => item.label)).toEqual([
      '需求取消',
      '重复',
      '无效',
      '已合并',
      '放弃',
    ]);
  });
});

describe('illegalTransitionMessage', () => {
  it('rejects closing a completed task before any request', () => {
    expect(illegalTransitionMessage('DONE', 'CLOSED')).toBe('已完成的任务不能关闭');
    expect(illegalTransitionMessage('TODO', 'IN_PROGRESS')).toBeNull();
  });
});
