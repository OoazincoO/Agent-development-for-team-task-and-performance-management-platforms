import type { DailyDraftPayload, ReportWritePayload } from '@/api/types';

export function isDailyDraftPayload(value: unknown): value is DailyDraftPayload {
  if (!value || typeof value !== 'object') return false;
  const record = value as Record<string, unknown>;
  return Array.isArray(record.done) && Array.isArray(record.hours) && typeof record.summary === 'string';
}

export function reportFromDailyDraft(
  date: string,
  draft: DailyDraftPayload,
  aiDraftId: string,
): ReportWritePayload {
  const items = draft.hours
    .filter((item) => item.value >= 0.5)
    .map((item) => ({
      taskId: item.taskRef.startsWith('T-') ? item.taskRef.slice(2) : item.taskRef,
      content: `${item.taskRef} 工时 ${item.value}${item.needsConfirm ? '（待确认）' : ''}`,
      hours: item.value,
    }));
  if (items.length === 0) {
    const fallback = [...draft.done, ...draft.inProgress]
      .map((item) => item.text)
      .filter(Boolean)
      .join('；');
    items.push({
      taskId: '',
      content: fallback || draft.summary || '今日工作记录',
      hours: 0.5,
    });
  }
  const problems = draft.blockers.map((item) => item.text).filter(Boolean).join('\n');
  const tomorrowPlan = draft.planTomorrow.map((item) => item.text).filter(Boolean).join('\n');
  return {
    reportDate: date,
    problems: problems || draft.summary,
    tomorrowPlan,
    source: 'AI_DRAFT',
    aiDraftId,
    items: items.map((item) => ({
      taskId: item.taskId || null,
      content: item.content,
      hours: item.hours,
    })),
  };
}
