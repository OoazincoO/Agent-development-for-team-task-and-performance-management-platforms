import { describe, expect, it } from 'vitest';
import { reportFromDailyDraft } from './dailyDraft';

describe('reportFromDailyDraft', () => {
  it('maps AI hours and blockers into the report write payload', () => {
    const payload = reportFromDailyDraft(
      '2026-12-18',
      {
        done: [{ text: '完成导出', refs: ['A1'] }],
        inProgress: [],
        blockers: [{ text: '等待权限', refs: ['A2'] }],
        planTomorrow: [{ text: '补测试', suggested: true }],
        hours: [{ taskRef: 'T-1001', value: 3, needsConfirm: false }],
        summary: '今日完成导出接口',
      },
      '99',
    );
    expect(payload.source).toBe('AI_DRAFT');
    expect(payload.aiDraftId).toBe('99');
    expect(payload.items[0]?.taskId).toBe('1001');
    expect(payload.items[0]?.hours).toBe(3);
    expect(payload.problems).toBe('等待权限');
    expect(payload.tomorrowPlan).toBe('补测试');
  });
});
