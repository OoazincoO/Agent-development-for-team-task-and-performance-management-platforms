import { ApiError } from './errors';
import { aiApiBase, request, streamSse } from './http';
import type { AiCapabilities, AiDraftView } from './types';

export interface AiStreamResult {
  draftId: string;
  traceId: string;
  mode?: string;
  degradeReason?: string;
  warnings: string[];
  items: unknown[];
}

function aiRequest<T>(path: string, options: Parameters<typeof request>[1] = {}): Promise<T> {
  return request<T>(path, { ...options, baseUrl: aiApiBase() });
}

export function fetchAiCapabilities(): Promise<AiCapabilities> {
  return aiRequest<AiCapabilities>('/capabilities');
}

export function fetchAiDraft(id: string): Promise<AiDraftView> {
  return aiRequest<AiDraftView>(`/drafts/${encodeURIComponent(id)}`);
}

export function confirmAiDraft(
  id: string,
  draftVersion: number,
  content?: unknown,
): Promise<{ status: string; committedIds?: Array<string | number>; traceId: string }> {
  return aiRequest(`/drafts/${encodeURIComponent(id)}/confirm`, {
    method: 'POST',
    body: content === undefined ? { draftVersion } : { draftVersion, content },
  });
}

export function discardAiDraft(id: string): Promise<void> {
  return aiRequest<void>(`/drafts/${encodeURIComponent(id)}/discard`, {
    method: 'POST',
    body: {},
  });
}

export async function streamSplit(taskId: string): Promise<AiStreamResult> {
  return streamFeature('/split', { taskId: Number(taskId) });
}

export async function streamDailyDraft(date: string): Promise<AiStreamResult> {
  return streamFeature('/daily-report/draft', { date });
}

async function streamFeature(path: string, body: unknown): Promise<AiStreamResult> {
  const items: unknown[] = [];
  const state: { done: Record<string, unknown> | null; error: ApiError | null } = {
    done: null,
    error: null,
  };
  try {
    await streamSse(
      path,
      body,
      {
        onEvent(event, data) {
          if (event === 'item') items.push(data);
          if (event === 'done' && data && typeof data === 'object') {
            state.done = data as Record<string, unknown>;
          }
          if (event === 'error' && data && typeof data === 'object') {
            const record = data as Record<string, unknown>;
            state.error = new ApiError(
              typeof record.message === 'string' ? record.message : 'AI 生成失败',
              422,
              typeof record.code === 'string' ? record.code : 'AI_ERROR',
              typeof record.traceId === 'string' ? record.traceId : '',
            );
          }
        },
      },
      { baseUrl: aiApiBase() },
    );
  } catch (error) {
    throw wrapAiUnavailable(error);
  }
  if (state.error) throw wrapAiUnavailable(state.error);
  const done = state.done;
  if (!done || typeof done.draftId !== 'string') {
    throw new ApiError('AI 服务没有返回草稿编号', 502, 'BAD_RESPONSE', '');
  }
  return {
    draftId: done.draftId,
    traceId: typeof done.traceId === 'string' ? done.traceId : '',
    mode: typeof done.mode === 'string' ? done.mode : undefined,
    degradeReason: typeof done.degradeReason === 'string' ? done.degradeReason : undefined,
    warnings: Array.isArray(done.warnings)
      ? done.warnings.filter((item): item is string => typeof item === 'string')
      : [],
    items,
  };
}

export function wrapAiUnavailable(error: unknown): ApiError {
  if (error instanceof ApiError) {
    if (error.status === 0 || error.code === 'HTTP_ERROR') {
      return new ApiError(
        'AI 助手暂时不可用。请确认服务已启动，且没有绕过登录鉴权。',
        error.status || 503,
        error.code,
        error.traceId,
      );
    }
    if (error.status === 401) {
      return new ApiError('AI 助手拒绝了当前登录态，请重新登录后再试。', 401, error.code, error.traceId);
    }
    if (error.status === 503 || error.code === 'UPSTREAM_UNAVAILABLE') {
      return new ApiError(
        error.message || 'AI 助手或模型网关暂时不可用，请稍后重试或改用手动填写。',
        error.status,
        error.code,
        error.traceId,
      );
    }
    return error;
  }
  return new ApiError(
    'AI 助手暂时不可用。请确认服务已启动，接口不可用时不会绕过鉴权。',
    503,
    'UPSTREAM_UNAVAILABLE',
    '',
  );
}
