export type TaskStatus = 'TODO' | 'IN_PROGRESS' | 'PENDING_ACCEPT' | 'DONE' | 'CLOSED';
export type Priority = 'P0' | 'P1' | 'P2' | 'P3';
export type TaskAction = 'start' | 'submit' | 'accept' | 'reject' | 'reopen' | 'close';

export interface Person {
  id: string;
  name: string;
}

export interface ChildProgress {
  done: number;
  total: number;
}

export interface PublicUser {
  id: string;
  name: string;
  tenantId: string;
  deptId: string;
  status: string;
  roles: string[];
  permissions: string[];
  dataScope: string;
  platformAdmin: boolean;
}

export interface LoginResult {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
  user: PublicUser;
}

export interface TaskSummary {
  id: string;
  title: string;
  status: TaskStatus;
  priority: Priority;
  assignee: Person;
  dueDate: string;
  blocked: boolean;
  version: number;
  parentId: string | null;
  childProgress: ChildProgress | null;
}

export interface TaskDetail extends TaskSummary {
  description: string;
  creator: Person;
  deptName: string;
  blockedReason: string | null;
  closeReason: string | null;
  lastReason: string | null;
  parentTitle: string | null;
}

export interface BoardColumn {
  status: TaskStatus;
  tasks: TaskSummary[];
}

export interface BoardResponse {
  dim: 'status';
  columns: Array<{
    status: TaskStatus;
    tasks: TaskSummary[];
  }>;
}

export interface TransitPayload {
  version: number;
  toStatus: TaskStatus;
  reason?: string;
  closeReason?: string;
}

export interface CaptchaResult {
  captchaId: string;
  imageSvg: string;
}
