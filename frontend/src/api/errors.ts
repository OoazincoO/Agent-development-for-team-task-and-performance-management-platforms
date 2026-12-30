export interface ApiFieldError {
  field: string;
  message: string;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly traceId: string;
  readonly details: ApiFieldError[];

  constructor(
    message: string,
    status: number,
    code: string,
    traceId: string,
    details: ApiFieldError[] = [],
  ) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.traceId = traceId;
    this.details = details;
  }
}

export function formatApiError(error: unknown, fallback: string): string {
  if (!(error instanceof ApiError)) return fallback;
  const prefix = statusHint(error.status);
  const message = prefix && !error.message.includes(prefix) ? `${prefix}：${error.message}` : error.message;
  return error.traceId ? `${message}（追踪号 ${error.traceId}）` : message;
}

function statusHint(status: number): string {
  if (status === 403) return '没有权限';
  if (status === 404) return '记录不存在或不可见';
  if (status === 409) return '数据已被更新或状态冲突';
  if (status === 422) return '当前操作不被允许';
  return '';
}
