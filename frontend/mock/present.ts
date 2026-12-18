import { getState } from './state.ts';
import type { Account, MockTask, Person, TaskStatus } from './types.ts';

export interface PublicUser {
  id: string;
  name: string;
  tenantId: string;
  deptId: string;
  status: 'ACTIVE';
  roles: string[];
  permissions: string[];
  dataScope: Account['dataScope'];
  platformAdmin: boolean;
}

export interface ChildProgress {
  done: number;
  total: number;
}

export interface TaskSummary {
  id: string;
  title: string;
  status: TaskStatus;
  priority: MockTask['priority'];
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

export function toPublicUser(account: Account): PublicUser {
  return {
    id: account.id,
    name: account.name,
    tenantId: account.tenantId,
    deptId: account.deptId,
    status: 'ACTIVE',
    roles: account.roles,
    permissions: account.permissions,
    dataScope: account.dataScope,
    platformAdmin: account.platformAdmin,
  };
}

function person(id: string): Person {
  const found = getState().people.find((item) => item.id === id);
  return { id, name: found?.name ?? '未知' };
}

function childProgress(task: MockTask, tasks: MockTask[]): ChildProgress | null {
  const children = tasks.filter((item) => item.parentId === task.id);
  if (children.length === 0) return null;
  const active = children.filter((item) => item.status !== 'CLOSED');
  return {
    done: active.filter((item) => item.status === 'DONE').length,
    total: active.length,
  };
}

export function toSummary(task: MockTask, tasks: MockTask[]): TaskSummary {
  return {
    id: task.id,
    title: task.title,
    status: task.status,
    priority: task.priority,
    assignee: person(task.assigneeId),
    dueDate: task.dueDate,
    blocked: task.blocked,
    version: task.version,
    parentId: task.parentId,
    childProgress: childProgress(task, tasks),
  };
}

export function toDetail(task: MockTask, tasks: MockTask[]): TaskDetail {
  const parent = task.parentId ? tasks.find((item) => item.id === task.parentId) : undefined;
  return {
    ...toSummary(task, tasks),
    description: task.description,
    creator: person(task.creatorId),
    deptName: task.deptName,
    blockedReason: task.blockedReason,
    closeReason: task.closeReason,
    lastReason: task.lastReason,
    parentTitle: parent?.title ?? null,
  };
}
