export const TASK_STATUSES = ['TODO', 'IN_PROGRESS', 'PENDING_ACCEPT', 'DONE', 'CLOSED'] as const;

export type TaskStatus = (typeof TASK_STATUSES)[number];
export type Priority = 'P0' | 'P1' | 'P2' | 'P3';
export type TaskAction = 'start' | 'submit' | 'accept' | 'reject' | 'reopen' | 'close';

export interface Account {
  id: string;
  email: string;
  password: string;
  name: string;
  tenantId: string;
  deptId: string;
  roles: string[];
  permissions: string[];
  dataScope: 'SELF' | 'DEPT_AND_SUB' | 'ALL';
  platformAdmin: boolean;
}

export interface Person {
  id: string;
  name: string;
}

export interface MockTask {
  id: string;
  title: string;
  description: string;
  status: TaskStatus;
  priority: Priority;
  assigneeId: string;
  creatorId: string;
  deptName: string;
  dueDate: string;
  blocked: boolean;
  blockedReason: string | null;
  closeReason: string | null;
  lastReason: string | null;
  parentId: string | null;
  version: number;
}

export interface AccessRecord {
  userId: string;
  familyId: string;
  expiresAt: number;
}

export interface RefreshRecord {
  token: string;
  csrf: string;
  userId: string;
  familyId: string;
  expiresAt: number;
  revoked: boolean;
}

export interface FailureRecord {
  count: number;
  lockedUntil?: number;
}

export class HttpError extends Error {
  readonly status: number;
  readonly code: string;
  readonly details: unknown;

  constructor(status: number, code: string, message: string, details: unknown = []) {
    super(message);
    this.name = 'HttpError';
    this.status = status;
    this.code = code;
    this.details = details;
  }
}
