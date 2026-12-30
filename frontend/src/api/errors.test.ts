import { describe, expect, it } from 'vitest';
import { ApiError, formatApiError } from './errors';
import { requestCredentials } from './http';

describe('formatApiError', () => {
  it('keeps field details and appends the trace id', () => {
    const error = new ApiError('参数校验失败', 400, 'VALIDATION_ERROR', 'trace-9', [
      { field: 'captchaRequired', message: 'true' },
    ]);
    expect(error.details).toEqual([{ field: 'captchaRequired', message: 'true' }]);
    expect(formatApiError(error, '失败')).toBe('参数校验失败（追踪号 trace-9）');
  });

  it('adds a status hint for conflict and permission errors', () => {
    const error = new ApiError('任务已被他人更新，请刷新看板', 409, 'CONFLICT', 'trace-409');
    expect(formatApiError(error, '失败')).toBe(
      '数据已被更新或状态冲突：任务已被他人更新，请刷新看板（追踪号 trace-409）',
    );
  });
});

describe('requestCredentials', () => {
  it('sends cookies on auth calls only when the API is cross-origin', () => {
    expect(requestCredentials('/auth/logout', '/api/v1')).toBe('same-origin');
    expect(requestCredentials('/tasks/board', 'https://api.example.test/api/v1')).toBe(
      'same-origin',
    );
    expect(requestCredentials('/auth/refresh', 'https://api.example.test/api/v1')).toBe('include');
  });
});
