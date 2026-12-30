import { ApiError } from './errors';
import { request } from './http';
import type {
  BlockedPayload,
  BoardResponse,
  DirectoryUser,
  DueChangeDecisionPayload,
  DueChangePayload,
  DueChangeResult,
  PageResponse,
  TaskAction,
  TaskDetail,
  TaskSummary,
  TaskWritePayload,
  TransitPayload,
} from './types';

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

export function createTask(payload: TaskWritePayload): Promise<TaskDetail> {
  return request<TaskDetail>('/tasks', {
    method: 'POST',
    body: payload,
    idempotent: true,
  });
}

export function updateTask(id: string, payload: TaskWritePayload): Promise<TaskDetail> {
  return request<TaskDetail>(`/tasks/${encodeURIComponent(id)}`, {
    method: 'PATCH',
    body: payload,
    idempotent: true,
  });
}

export function transitTask(
  id: string,
  action: TaskAction,
  payload: TransitPayload,
): Promise<TaskDetail> {
  return request<TaskDetail>(`/tasks/${encodeURIComponent(id)}/actions/${action}`, {
    method: 'POST',
    body: payload,
    idempotent: true,
  });
}

export function changeBlocked(id: string, payload: BlockedPayload): Promise<TaskDetail> {
  return request<TaskDetail>(`/tasks/${encodeURIComponent(id)}/blocked`, {
    method: 'POST',
    body: payload,
    idempotent: true,
  });
}

export function requestDueChange(id: string, payload: DueChangePayload): Promise<DueChangeResult> {
  return request<DueChangeResult>(`/tasks/${encodeURIComponent(id)}/due-changes`, {
    method: 'POST',
    body: payload,
    idempotent: true,
  });
}

export function approveDueChange(
  id: string,
  payload: DueChangeDecisionPayload = { approved: true },
): Promise<DueChangeResult> {
  return request<DueChangeResult>(`/due-changes/${encodeURIComponent(id)}/approve`, {
    method: 'POST',
    body: payload,
    idempotent: true,
  });
}

export async function fetchDirectoryUsers(): Promise<DirectoryUser[]> {
  const data = await request<PageResponse<DirectoryUser>>('/users?page=1&size=100');
  return Array.isArray(data?.items) ? data.items : [];
}

export async function fetchVisibleTasks(): Promise<TaskSummary[]> {
  const data = await request<PageResponse<TaskSummary>>('/tasks?page=1&size=100');
  return Array.isArray(data?.items) ? data.items : [];
}
