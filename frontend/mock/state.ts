import { randomBytes, randomUUID } from 'node:crypto';
import type {
  AccessRecord,
  Account,
  FailureRecord,
  MockTask,
  Person,
  RefreshRecord,
} from './types.ts';

const ACCESS_TTL_MS = 15 * 60 * 1000;
const REFRESH_TTL_MS = 7 * 24 * 60 * 60 * 1000;

export interface MockState {
  accounts: Account[];
  people: Person[];
  tasks: MockTask[];
  accessTokens: Map<string, AccessRecord>;
  refreshTokens: Map<string, RefreshRecord>;
  failures: Map<string, FailureRecord>;
  idempotency: Map<string, unknown>;
  captchas: Map<string, { code: string; expiresAt: number }>;
  usedOtps: Map<string, { code: string; expiresAt: number }>;
}

function isoDay(offset: number): string {
  const date = new Date();
  date.setHours(12, 0, 0, 0);
  date.setDate(date.getDate() + offset);
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${date.getFullYear()}-${month}-${day}`;
}

function createState(): MockState {
  const people: Person[] = [
    { id: '1', name: '管理员' },
    { id: '31', name: '林晓' },
    { id: '21', name: '周衡' },
    { id: '32', name: '陈可' },
  ];
  // 口令是公开演示值，满足后端「至少 8 位」的校验。真实环境使用 BCrypt。
  const accounts: Account[] = [
    {
      id: '1',
      email: 'admin@example.com',
      password: 'demo-pass',
      name: '管理员',
      tenantId: '1',
      deptId: '3',
      roles: ['SUPER_ADMIN'],
      permissions: ['task:read', 'task:accept', 'task:close'],
      dataScope: 'ALL',
      platformAdmin: true,
    },
    {
      id: '31',
      email: 'employee@example.com',
      password: 'demo-pass',
      name: '林晓',
      tenantId: '1',
      deptId: '3',
      roles: ['EMPLOYEE'],
      permissions: ['task:read'],
      dataScope: 'SELF',
      platformAdmin: false,
    },
    {
      id: '21',
      email: 'leader@example.com',
      password: 'demo-pass',
      name: '周衡',
      tenantId: '1',
      deptId: '3',
      roles: ['DEPT_LEADER'],
      permissions: ['task:read', 'task:accept', 'task:close'],
      dataScope: 'DEPT_AND_SUB',
      platformAdmin: false,
    },
  ];

  const tasks: MockTask[] = [
    {
      id: 'task-fields',
      title: '整理迭代任务字段',
      description: '把标题、负责人、优先级和截止日期整理成看板卡片要展示的字段。',
      status: 'TODO',
      priority: 'P2',
      assigneeId: '31',
      creatorId: '21',
      deptName: '研发部',
      dueDate: isoDay(10),
      blocked: false,
      blockedReason: null,
      closeReason: null,
      lastReason: null,
      parentId: null,
      version: 1,
    },
    {
      id: 'task-login-lock',
      title: '补齐登录失败锁定',
      description: '连续失败 5 次后锁定 15 分钟。原型只在 mock 里计数。',
      status: 'IN_PROGRESS',
      priority: 'P1',
      assigneeId: '31',
      creatorId: '21',
      deptName: '研发部',
      dueDate: isoDay(1),
      blocked: false,
      blockedReason: null,
      closeReason: null,
      lastReason: null,
      parentId: null,
      version: 3,
    },
    {
      id: 'task-state-machine',
      title: '打通任务状态机',
      description: '父任务提交验收前，子任务需要先完成或关闭。',
      status: 'IN_PROGRESS',
      priority: 'P0',
      assigneeId: '31',
      creatorId: '21',
      deptName: '研发部',
      dueDate: isoDay(6),
      blocked: false,
      blockedReason: null,
      closeReason: null,
      lastReason: null,
      parentId: null,
      version: 2,
    },
    {
      id: 'task-accept-rules',
      title: '核对验收权限',
      description: '确认负责人不能给自己的任务点验收。',
      status: 'TODO',
      priority: 'P1',
      assigneeId: '31',
      creatorId: '21',
      deptName: '研发部',
      dueDate: isoDay(4),
      blocked: false,
      blockedReason: null,
      closeReason: null,
      lastReason: null,
      parentId: 'task-state-machine',
      version: 1,
    },
    {
      id: 'task-drag-rollback',
      title: '自测看板拖拽回滚',
      description: [
        '这张卡的创建人和负责人都是林晓，拖到「已完成」应被拒绝并回到原列。',
        '',
        '描述中的 <b>标记</b> 应作为文本显示。',
        '',
        '- 核对状态',
        '- 核对负责人',
      ].join('\n'),
      status: 'PENDING_ACCEPT',
      priority: 'P0',
      assigneeId: '31',
      creatorId: '31',
      deptName: '研发部',
      dueDate: isoDay(-3),
      blocked: false,
      blockedReason: null,
      closeReason: null,
      lastReason: null,
      parentId: null,
      version: 4,
    },
    {
      id: 'task-error-codes',
      title: '评审接口错误码',
      description: '林晓是创建人，陈可是负责人。林晓可以把这张卡拖到已完成。',
      status: 'PENDING_ACCEPT',
      priority: 'P2',
      assigneeId: '32',
      creatorId: '31',
      deptName: '研发部',
      dueDate: isoDay(8),
      blocked: false,
      blockedReason: null,
      closeReason: null,
      lastReason: null,
      parentId: null,
      version: 2,
    },
    {
      id: 'task-weekly',
      title: '输出周报口径说明',
      description: '已完成是成功终态，不能再拖到已关闭。',
      status: 'DONE',
      priority: 'P3',
      assigneeId: '21',
      creatorId: '21',
      deptName: '研发部',
      dueDate: isoDay(-12),
      blocked: false,
      blockedReason: null,
      closeReason: null,
      lastReason: null,
      parentId: null,
      version: 5,
    },
    {
      id: 'task-old-export',
      title: '下线旧导出入口',
      description: '已关闭的示例卡。关闭原因是需求取消。',
      status: 'CLOSED',
      priority: 'P3',
      assigneeId: '32',
      creatorId: '21',
      deptName: '研发部',
      dueDate: isoDay(-20),
      blocked: false,
      blockedReason: null,
      closeReason: 'CANCELLED',
      lastReason: null,
      parentId: null,
      version: 6,
    },
    {
      id: 'task-design-block',
      title: '等待设计稿再排期',
      description: '阻塞是标记，不是状态。卡片上会显示阻塞。',
      status: 'TODO',
      priority: 'P1',
      assigneeId: '31',
      creatorId: '21',
      deptName: '研发部',
      dueDate: isoDay(2),
      blocked: true,
      blockedReason: '设计稿还没定稿',
      closeReason: null,
      lastReason: null,
      parentId: null,
      version: 1,
    },
  ];

  return {
    accounts,
    people,
    tasks,
    accessTokens: new Map(),
    refreshTokens: new Map(),
    failures: new Map(),
    idempotency: new Map(),
    captchas: new Map(),
    usedOtps: new Map(),
  };
}

const GLOBAL_KEY = '__teamtaskMockState';

export function getState(): MockState {
  const holder = globalThis as typeof globalThis & { [GLOBAL_KEY]?: MockState };
  if (!holder[GLOBAL_KEY]) holder[GLOBAL_KEY] = createState();
  return holder[GLOBAL_KEY];
}

export function resetMockState(): void {
  const holder = globalThis as typeof globalThis & { [GLOBAL_KEY]?: MockState };
  holder[GLOBAL_KEY] = createState();
}

export function issueFamily(userId: string): {
  accessToken: string;
  refreshToken: string;
  csrf: string;
} {
  const familyId = randomUUID();
  const csrf = randomBytes(18).toString('base64url');
  return {
    accessToken: issueAccess(userId, familyId),
    refreshToken: issueRefresh(userId, familyId, csrf),
    csrf,
  };
}

export function issueAccess(userId: string, familyId: string): string {
  const token = `atk_${randomBytes(24).toString('base64url')}`;
  getState().accessTokens.set(token, {
    userId,
    familyId,
    expiresAt: Date.now() + ACCESS_TTL_MS,
  });
  return token;
}

export function issueRefresh(userId: string, familyId: string, csrf: string): string {
  const token = `rt_${randomBytes(32).toString('base64url')}`;
  getState().refreshTokens.set(token, {
    token,
    csrf,
    userId,
    familyId,
    expiresAt: Date.now() + REFRESH_TTL_MS,
    revoked: false,
  });
  return token;
}

export function revokeFamily(familyId: string): void {
  const state = getState();
  for (const [token, record] of state.refreshTokens) {
    if (record.familyId === familyId) state.refreshTokens.delete(token);
  }
  for (const [token, record] of state.accessTokens) {
    if (record.familyId === familyId) state.accessTokens.delete(token);
  }
}

export function readAccount(userId: string): Account | undefined {
  return getState().accounts.find((account) => account.id === userId);
}
