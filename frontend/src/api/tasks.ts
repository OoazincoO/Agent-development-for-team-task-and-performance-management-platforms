import { ApiError } from './errors';
import { request } from './http';
import type { BoardResponse, TaskAction, TaskDetail, TransitPayload } from './types';

export async function fetchBoard(): Promise<BoardResponse> {
  const data = await request<BoardResponse>('/tasks/board?dim=status');
  if (!data || !Array.isArray(data.columns)) {
    throw new ApiError('看板响应格式不正确', 500, 'BAD_RESPONSE', '');
  }
  return data;
}

export function fetchTask(id: string): Promise<TaskDetail> {
  return request<TaskDetail>(`/tasks/${encodeURIComponent(id)}`);
}

export function transitTask(
  id: string,
  action: TaskAction | 'unsupported',
  payload: TransitPayload,
): Promise<TaskDetail> {
  return request<TaskDetail>(`/tasks/${encodeURIComponent(id)}/actions/${action}`, {
    method: 'POST',
    body: payload,
    idempotent: true,
  });
}
