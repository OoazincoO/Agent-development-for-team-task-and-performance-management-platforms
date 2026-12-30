import { describe, expect, it } from 'vitest';
import { childProgressLabel, parentTitleLabel } from './progress';

describe('data-scope display', () => {
  it('hides child progress when the backend returns null', () => {
    expect(childProgressLabel(null)).toBe('');
    expect(childProgressLabel({ done: 1, total: 2 })).toBe('子任务 1/2');
  });

  it('does not invent a parent title when it is filtered out', () => {
    expect(parentTitleLabel('88', null)).toBe('父任务不在当前数据范围内');
    expect(parentTitleLabel('88', '可见父任务')).toBe('可见父任务');
    expect(parentTitleLabel(null, null)).toBe('');
  });
});
