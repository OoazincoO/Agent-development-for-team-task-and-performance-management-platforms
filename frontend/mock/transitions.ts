import { CLOSE_REASON_CODES } from '../src/constants/closeReasons.ts';
import { getState } from './state.ts';
import {
  HttpError,
  type Account,
  type MockTask,
  type TaskAction,
  type TaskStatus,
} from './types.ts';

const STATUS_LABEL: Record<TaskStatus, string> = {
  TODO: '待开始',
  IN_PROGRESS: '进行中',
  PENDING_ACCEPT: '待验收',
  DONE: '已完成',
  CLOSED: '已关闭',
};

const UNFINISHED = new Set<TaskStatus>(['TODO', 'IN_PROGRESS', 'PENDING_ACCEPT']);

const ACTION_TARGET: Record<TaskAction, TaskStatus> = {
  start: 'IN_PROGRESS',
  submit: 'PENDING_ACCEPT',
  accept: 'DONE',
  reject: 'IN_PROGRESS',
  reopen: 'IN_PROGRESS',
  close: 'CLOSED',
};

const ACTION_FROM: Record<Exclude<TaskAction, 'close'>, TaskStatus> = {
  start: 'TODO',
  submit: 'IN_PROGRESS',
  accept: 'PENDING_ACCEPT',
  reject: 'PENDING_ACCEPT',
  reopen: 'DONE',
};

function isLeader(account: Account): boolean {
  return account.roles.includes('DEPT_LEADER') || account.roles.includes('SUPER_ADMIN');
}

function canAccept(account: Account, task: MockTask): boolean {
  if (isLeader(account)) return true;
  return account.id === task.creatorId && account.id !== task.assigneeId;
}

export function applyTransition(
  account: Account,
  task: MockTask,
  action: string,
  reason: string,
  closeReason: string,
): void {
  if (!(action in ACTION_TARGET)) {
    throw new HttpError(409, 'CONFLICT', '无法识别的状态动作');
  }
  const taskAction = action as TaskAction;
  const toStatus = ACTION_TARGET[taskAction];
  if (task.status === 'CLOSED') {
    throw new HttpError(409, 'CONFLICT', '已关闭的任务不能再迁移');
  }
  if (taskAction === 'close' && task.status === 'DONE') {
    throw new HttpError(409, 'CONFLICT', '已完成的任务不能关闭');
  }
  if (taskAction === 'close' && !UNFINISHED.has(task.status)) {
    throw new HttpError(409, 'CONFLICT', '只有未完成的任务可以关闭');
  }
  if (taskAction !== 'close' && ACTION_FROM[taskAction] !== task.status) {
    throw new HttpError(
      409,
      'CONFLICT',
      `不能从「${STATUS_LABEL[task.status]}」直接进入「${STATUS_LABEL[toStatus]}」`,
    );
  }

  if (action === 'start' && account.id !== task.assigneeId) {
    throw new HttpError(403, 'FORBIDDEN', '只有负责人可以开始任务');
  }
  if (action === 'submit') {
    if (account.id !== task.assigneeId) {
      throw new HttpError(403, 'FORBIDDEN', '只有负责人可以提交验收');
    }
    const unfinished = getState().tasks.some(
      (item) => item.parentId === task.id && item.status !== 'DONE' && item.status !== 'CLOSED',
    );
    if (unfinished) {
      throw new HttpError(409, 'CONFLICT', '子任务未全部完成或关闭，无法提交验收');
    }
  }
  if (action === 'accept' && !canAccept(account, task)) {
    throw new HttpError(403, 'FORBIDDEN', '需创建人或主管验收');
  }
  if (action === 'reject' || action === 'reopen') {
    if (account.id !== task.creatorId && !isLeader(account)) {
      throw new HttpError(
        403,
        'FORBIDDEN',
        action === 'reject' ? '只有创建人或主管可以驳回' : '只有创建人或主管可以重新打开',
      );
    }
    if (!reason) {
      throw new HttpError(
        422,
        'BUSINESS_RULE',
        action === 'reject' ? '驳回时必须填写原因' : '重新打开时必须填写原因',
      );
    }
  }
  if (action === 'close') {
    if (!isLeader(account)) {
      throw new HttpError(403, 'FORBIDDEN', '只有部门主管可以关闭任务');
    }
    if (!CLOSE_REASON_CODES.has(closeReason)) {
      throw new HttpError(422, 'BUSINESS_RULE', '关闭时必须填写关闭原因');
    }
  }

  task.status = toStatus;
  task.version += 1;
  if (action === 'reject' || action === 'reopen') {
    task.lastReason = reason;
  } else if (action === 'close') {
    task.closeReason = closeReason;
    task.lastReason = null;
  } else {
    task.lastReason = null;
  }
}
