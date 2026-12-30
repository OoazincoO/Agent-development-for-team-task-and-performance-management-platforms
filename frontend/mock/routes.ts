import { randomBytes, randomUUID } from 'node:crypto';
import type { IncomingMessage, ServerResponse } from 'node:http';
import {
  clearSessionCookies,
  isRecord,
  readCookie,
  readJson,
  readString,
  sendEmpty,
  sendError,
  sendJson,
  writeSessionCookies,
} from './http.ts';
import { toDetail, toPublicUser, toSummary } from './present.ts';
import {
  getState,
  issueAccess,
  issueFamily,
  issueRefresh,
  readAccount,
  revokeFamily,
} from './state.ts';
import { applyTransition } from './transitions.ts';
import { HttpError, TASK_STATUSES, type Account } from './types.ts';

const LOCK_MS = 15 * 60 * 1000;
const MAX_FAILURES = 5;

function sessionBody(account: Account, accessToken: string) {
  return {
    accessToken,
    tokenType: 'Bearer',
    expiresIn: 15 * 60,
    user: toPublicUser(account),
  };
}

function requireUser(req: IncomingMessage): Account {
  const header = req.headers.authorization;
  if (!header?.startsWith('Bearer ')) {
    throw new HttpError(401, 'UNAUTHORIZED', '未登录');
  }
  const record = getState().accessTokens.get(header.slice('Bearer '.length).trim());
  if (!record || record.expiresAt <= Date.now()) {
    throw new HttpError(401, 'UNAUTHORIZED', '未登录或登录已过期');
  }
  const account = readAccount(record.userId);
  if (!account) throw new HttpError(401, 'UNAUTHORIZED', '未登录');
  return account;
}

function verifyCsrf(req: IncomingMessage): void {
  const header = req.headers['x-csrf-token'];
  const csrfHeader = Array.isArray(header) ? header[0] : header;
  const csrfCookie = readCookie(req.headers.cookie, 'csrf_token');
  if (!csrfHeader || !csrfCookie || csrfHeader !== csrfCookie) {
    throw new HttpError(403, 'CSRF_REJECTED', 'CSRF 令牌无效');
  }
}

async function handleLogin(req: IncomingMessage, res: ServerResponse): Promise<void> {
  const body = await readJson(req);
  if (!isRecord(body)) throw new HttpError(400, 'VALIDATION_ERROR', '请求体格式不正确');
  const tenantCode = readString(body.tenantCode).trim();
  const email = readString(body.email).trim().toLowerCase();
  const password = readString(body.password);
  const details = [];
  if (!/^[A-Za-z0-9][A-Za-z0-9-]{1,62}$/.test(tenantCode)) {
    details.push({ field: 'tenantCode', message: '格式不正确' });
  }
  if (!email.includes('@')) details.push({ field: 'email', message: '邮箱格式不正确' });
  if (password.length < 8 || password.length > 72) {
    details.push({ field: 'password', message: '长度必须在 8 到 72 之间' });
  }
  if (details.length > 0) {
    throw new HttpError(400, 'VALIDATION_ERROR', '参数校验失败', details);
  }
  if (tenantCode !== 'demo') {
    throw new HttpError(401, 'INVALID_CREDENTIALS', '账号或密码错误');
  }
  const state = getState();
  const failureKey = `${tenantCode}:${email}`;
  const failure = state.failures.get(failureKey);
  if (failure?.lockedUntil && failure.lockedUntil > Date.now()) {
    throw new HttpError(429, 'ACCOUNT_LOCKED', '连续失败次数过多，账号已锁定 15 分钟');
  }
  if ((failure?.count ?? 0) >= 2) {
    const captchaId = readString(body.captchaId);
    const captchaCode = readString(body.captchaCode).trim().toUpperCase();
    const captcha = state.captchas.get(captchaId);
    const captchaDetail = [{ field: 'captchaRequired', message: 'true' }];
    if (!captcha || captcha.expiresAt <= Date.now()) {
      throw new HttpError(400, 'CAPTCHA_REQUIRED', '请填写验证码', captchaDetail);
    }
    if (captcha.code !== captchaCode) {
      throw new HttpError(400, 'CAPTCHA_INVALID', '验证码不正确', captchaDetail);
    }
    state.captchas.delete(captchaId);
  }

  const account = state.accounts.find((item) => item.email === email && item.password === password);
  if (account && (account.platformAdmin || account.roles.includes('SUPER_ADMIN'))) {
    const otp = readString(body.otp).trim();
    if (!otp) throw new HttpError(401, 'TOTP_REQUIRED', '需要二次验证');
    if (!/^\d{6}$/.test(otp)) throw new HttpError(401, 'TOTP_INVALID', '动态验证码不正确');
    const used = state.usedOtps.get(account.id);
    if (used && used.expiresAt > Date.now() && used.code === otp) {
      throw new HttpError(401, 'TOTP_REUSED', '二次验证码已使用');
    }
    state.usedOtps.set(account.id, { code: otp, expiresAt: Date.now() + 90_000 });
  }
  if (!account) {
    const count = (failure?.count ?? 0) + 1;
    if (count >= MAX_FAILURES) {
      state.failures.set(failureKey, { count, lockedUntil: Date.now() + LOCK_MS });
      throw new HttpError(429, 'ACCOUNT_LOCKED', '连续失败次数过多，账号已锁定 15 分钟');
    }
    state.failures.set(failureKey, { count });
    throw new HttpError(401, 'INVALID_CREDENTIALS', '账号或密码错误');
  }

  state.failures.delete(failureKey);
  const issued = issueFamily(account.id);
  writeSessionCookies(req, res, issued.refreshToken, issued.csrf);
  sendJson(res, 200, sessionBody(account, issued.accessToken));
}

function handleCaptcha(_req: IncomingMessage, res: ServerResponse): void {
  const id = randomUUID();
  const code = randomBytes(2).toString('hex').toUpperCase();
  getState().captchas.set(id, { code, expiresAt: Date.now() + 5 * 60 * 1000 });
  const imageSvg = `<svg xmlns="http://www.w3.org/2000/svg" width="120" height="40"><rect width="120" height="40" fill="#e7f3f2"/><text x="16" y="26" font-size="20" font-family="sans-serif" fill="#0f6b66">${code}</text></svg>`;
  sendJson(res, 200, { captchaId: id, imageSvg });
}

function handleRefresh(req: IncomingMessage, res: ServerResponse): void {
  verifyCsrf(req);
  const current = readCookie(req.headers.cookie, 'refresh_token');
  if (!current) throw new HttpError(401, 'UNAUTHORIZED', '缺少刷新令牌');
  const state = getState();
  const record = state.refreshTokens.get(current);
  if (!record || record.expiresAt <= Date.now()) {
    clearSessionCookies(req, res);
    throw new HttpError(401, 'UNAUTHORIZED', '未登录或登录已过期');
  }
  if (record.revoked) {
    revokeFamily(record.familyId);
    clearSessionCookies(req, res);
    throw new HttpError(401, 'REFRESH_REUSED', '刷新令牌已失效，请重新登录');
  }
  const csrfCookie = readCookie(req.headers.cookie, 'csrf_token');
  if (csrfCookie !== record.csrf) {
    throw new HttpError(403, 'CSRF_REJECTED', 'CSRF 令牌无效');
  }
  const account = readAccount(record.userId);
  if (!account) {
    clearSessionCookies(req, res);
    throw new HttpError(401, 'UNAUTHORIZED', '未登录或登录已过期');
  }
  record.revoked = true;
  const csrf = randomBytes(18).toString('base64url');
  const nextRefresh = issueRefresh(account.id, record.familyId, csrf);
  const accessToken = issueAccess(account.id, record.familyId);
  writeSessionCookies(req, res, nextRefresh, csrf);
  sendJson(res, 200, sessionBody(account, accessToken));
}

function handleLogout(req: IncomingMessage, res: ServerResponse): void {
  verifyCsrf(req);
  const refresh = readCookie(req.headers.cookie, 'refresh_token');
  if (!refresh) throw new HttpError(401, 'UNAUTHORIZED', '缺少刷新令牌');
  const record = getState().refreshTokens.get(refresh);
  if (!record) throw new HttpError(401, 'UNAUTHORIZED', '刷新令牌无效');
  revokeFamily(record.familyId);
  clearSessionCookies(req, res);
  sendEmpty(res, 204);
}

function handleMe(req: IncomingMessage, res: ServerResponse): void {
  sendJson(res, 200, toPublicUser(requireUser(req)));
}

function handleBoard(req: IncomingMessage, res: ServerResponse, url: URL): void {
  requireUser(req);
  const dim = url.searchParams.get('dim') ?? 'status';
  if (dim !== 'status') {
    throw new HttpError(400, 'VALIDATION_ERROR', '本期 mock 只支持按状态分列');
  }
  const tasks = getState().tasks;
  sendJson(res, 200, {
    dim: 'status',
    columns: TASK_STATUSES.map((status) => ({
      status,
      tasks: tasks.filter((task) => task.status === status).map((task) => toSummary(task, tasks)),
    })),
  });
}

function handleTask(req: IncomingMessage, res: ServerResponse, taskId: string): void {
  requireUser(req);
  const tasks = getState().tasks;
  const task = tasks.find((item) => item.id === taskId);
  if (!task) throw new HttpError(404, 'NOT_FOUND', '任务不存在');
  sendJson(res, 200, toDetail(task, tasks));
}

async function handleAction(
  req: IncomingMessage,
  res: ServerResponse,
  taskId: string,
  action: string,
): Promise<void> {
  const account = requireUser(req);
  const keyHeader = req.headers['idempotency-key'];
  const idempotencyKey = Array.isArray(keyHeader) ? keyHeader[0] : keyHeader;
  if (!idempotencyKey?.trim()) {
    throw new HttpError(400, 'IDEMPOTENCY_KEY_REQUIRED', '缺少 Idempotency-Key');
  }
  const cacheKey = `${account.id}:${idempotencyKey.trim()}`;
  const state = getState();
  const cached = state.idempotency.get(cacheKey);
  if (cached) {
    sendJson(res, 200, cached);
    return;
  }
  const body = await readJson(req);
  if (!isRecord(body)) throw new HttpError(400, 'VALIDATION_ERROR', '请求体格式不正确');
  if (typeof body.version !== 'number' || !Number.isInteger(body.version)) {
    throw new HttpError(400, 'VALIDATION_ERROR', '缺少任务版本号');
  }
  const task = state.tasks.find((item) => item.id === taskId);
  if (!task) throw new HttpError(404, 'NOT_FOUND', '任务不存在');
  if (task.version !== body.version) {
    throw new HttpError(409, 'CONFLICT', '任务已被他人更新，请刷新看板');
  }
  applyTransition(
    account,
    task,
    action,
    readString(body.reason).trim(),
    readString(body.closeReason).trim(),
  );
  const detail = toDetail(task, state.tasks);
  state.idempotency.set(cacheKey, detail);
  sendJson(res, 200, detail);
}

function requireIdempotency(req: IncomingMessage): void {
  const keyHeader = req.headers['idempotency-key'];
  const idempotencyKey = Array.isArray(keyHeader) ? keyHeader[0] : keyHeader;
  if (!idempotencyKey?.trim()) {
    throw new HttpError(400, 'IDEMPOTENCY_KEY_REQUIRED', '缺少 Idempotency-Key');
  }
}

function handleTaskList(req: IncomingMessage, res: ServerResponse): void {
  requireUser(req);
  const tasks = getState().tasks;
  sendJson(res, 200, {
    items: tasks.map((task) => toSummary(task, tasks)),
    total: tasks.length,
  });
}

function handleUsers(req: IncomingMessage, res: ServerResponse): void {
  requireUser(req);
  sendJson(res, 200, {
    items: getState().accounts.map((account) => ({
      id: account.id,
      name: account.name,
      deptId: account.deptId,
      status: 'ACTIVE',
      roles: account.roles,
      platformAdmin: account.platformAdmin,
    })),
    total: getState().accounts.length,
  });
}

async function handleCreateTask(req: IncomingMessage, res: ServerResponse): Promise<void> {
  const account = requireUser(req);
  requireIdempotency(req);
  const body = await readJson(req);
  if (!isRecord(body)) throw new HttpError(400, 'VALIDATION_ERROR', '请求体格式不正确');
  const title = readString(body.title).trim();
  const assigneeId = readString(body.assigneeId).trim();
  const dueDate = readString(body.dueDate).trim();
  if (!title || !assigneeId || !dueDate) {
    throw new HttpError(400, 'VALIDATION_ERROR', '缺少标题、负责人或截止日期');
  }
  const task = {
    id: `task-${Date.now()}`,
    title,
    description: readString(body.description),
    status: 'TODO' as const,
    priority: (readString(body.priority) || 'P2') as 'P0' | 'P1' | 'P2' | 'P3',
    assigneeId,
    creatorId: account.id,
    deptName: '研发部',
    dueDate,
    blocked: false,
    blockedReason: null,
    closeReason: null,
    lastReason: null,
    parentId: readString(body.parentId).trim() || null,
    version: 1,
  };
  getState().tasks.unshift(task);
  sendJson(res, 200, toDetail(task, getState().tasks));
}

async function handlePatchTask(req: IncomingMessage, res: ServerResponse, taskId: string): Promise<void> {
  requireUser(req);
  requireIdempotency(req);
  const body = await readJson(req);
  if (!isRecord(body)) throw new HttpError(400, 'VALIDATION_ERROR', '请求体格式不正确');
  const task = getState().tasks.find((item) => item.id === taskId);
  if (!task) throw new HttpError(404, 'NOT_FOUND', '任务不存在');
  if (typeof body.version === 'number' && task.version !== body.version) {
    throw new HttpError(409, 'CONFLICT', '任务已被他人更新，请刷新看板');
  }
  if (readString(body.title).trim()) task.title = readString(body.title).trim();
  if (typeof body.description === 'string') task.description = body.description;
  if (readString(body.priority)) task.priority = readString(body.priority) as typeof task.priority;
  task.version += 1;
  sendJson(res, 200, toDetail(task, getState().tasks));
}

async function handleBlocked(req: IncomingMessage, res: ServerResponse, taskId: string): Promise<void> {
  requireUser(req);
  requireIdempotency(req);
  const body = await readJson(req);
  if (!isRecord(body)) throw new HttpError(400, 'VALIDATION_ERROR', '请求体格式不正确');
  const task = getState().tasks.find((item) => item.id === taskId);
  if (!task) throw new HttpError(404, 'NOT_FOUND', '任务不存在');
  if (typeof body.version === 'number' && task.version !== body.version) {
    throw new HttpError(409, 'CONFLICT', '任务已被他人更新，请刷新看板');
  }
  task.blocked = body.blocked === true;
  task.blockedReason = task.blocked ? readString(body.reason) : null;
  task.version += 1;
  sendJson(res, 200, toDetail(task, getState().tasks));
}

async function handleDueChange(req: IncomingMessage, res: ServerResponse, taskId: string): Promise<void> {
  const account = requireUser(req);
  requireIdempotency(req);
  const body = await readJson(req);
  if (!isRecord(body)) throw new HttpError(400, 'VALIDATION_ERROR', '请求体格式不正确');
  const task = getState().tasks.find((item) => item.id === taskId);
  if (!task) throw new HttpError(404, 'NOT_FOUND', '任务不存在');
  const newDueDate = readString(body.newDueDate).trim();
  if (!newDueDate) throw new HttpError(400, 'VALIDATION_ERROR', '缺少新截止日期');
  const leader = account.roles.includes('DEPT_LEADER') || account.roles.includes('SUPER_ADMIN');
  if (leader) {
    task.dueDate = newDueDate;
    task.version += 1;
  }
  sendJson(res, 200, {
    id: `due-${Date.now()}`,
    taskId,
    oldDueDate: task.dueDate,
    newDueDate,
    reasonType: readString(body.reasonType) || 'OTHER',
    reason: readString(body.reason) || null,
    applicantId: account.id,
    approverId: leader ? account.id : null,
    status: leader ? 'APPLIED' : 'PENDING',
    resetsBaseline: readString(body.reasonType) === 'REQUIREMENT_CHANGE',
  });
}

async function handleApproveDue(req: IncomingMessage, res: ServerResponse, changeId: string): Promise<void> {
  const account = requireUser(req);
  requireIdempotency(req);
  if (!account.roles.includes('DEPT_LEADER') && !account.roles.includes('SUPER_ADMIN')) {
    throw new HttpError(403, 'FORBIDDEN', '只有主管可以审批改期');
  }
  sendJson(res, 200, {
    id: changeId,
    taskId: '',
    oldDueDate: '',
    newDueDate: '',
    reasonType: 'OTHER',
    reason: null,
    applicantId: account.id,
    approverId: account.id,
    status: 'APPROVED',
    resetsBaseline: false,
  });
}

interface MockReport {
  id: string;
  userId: string;
  deptId: string;
  reportDate: string;
  status: string;
  problems: string | null;
  tomorrowPlan: string | null;
  late: boolean;
  submittedAt: string | null;
  reviewedAt: string | null;
  reviewerId: string | null;
  reviewComment: string | null;
  returnReason: string | null;
  source: string;
  aiDraftId: string | null;
  version: number;
  hoursTotal: number;
  items: Array<{ id: string; taskId: string | null; content: string; hours: number }>;
}

const mockReports: MockReport[] = [];

function handleReportList(req: IncomingMessage, res: ServerResponse): void {
  requireUser(req);
  sendJson(res, 200, { items: mockReports, total: mockReports.length });
}

async function handleSaveReport(req: IncomingMessage, res: ServerResponse): Promise<void> {
  const account = requireUser(req);
  requireIdempotency(req);
  const body = await readJson(req);
  if (!isRecord(body)) throw new HttpError(400, 'VALIDATION_ERROR', '请求体格式不正确');
  const reportDate = readString(body.reportDate).trim();
  const items = Array.isArray(body.items) ? body.items : [];
  const mapped = items.flatMap((item, index) => {
    if (!isRecord(item)) return [];
    return [
      {
        id: `item-${index}`,
        taskId: readString(item.taskId).trim() || null,
        content: readString(item.content),
        hours: typeof item.hours === 'number' ? item.hours : 0.5,
      },
    ];
  });
  const existing = mockReports.find((item) => item.userId === account.id && item.reportDate === reportDate);
  const report: MockReport = existing ?? {
    id: `report-${Date.now()}`,
    userId: account.id,
    deptId: account.deptId,
    reportDate,
    status: 'DRAFT',
    problems: null,
    tomorrowPlan: null,
    late: false,
    submittedAt: null,
    reviewedAt: null,
    reviewerId: null,
    reviewComment: null,
    returnReason: null,
    source: 'MANUAL',
    aiDraftId: null,
    version: 1,
    hoursTotal: 0,
    items: [],
  };
  report.problems = readString(body.problems) || null;
  report.tomorrowPlan = readString(body.tomorrowPlan) || null;
  report.source = readString(body.source) || 'MANUAL';
  report.aiDraftId = readString(body.aiDraftId) || null;
  report.items = mapped;
  report.hoursTotal = mapped.reduce((sum, item) => sum + item.hours, 0);
  report.status = report.status === 'RETURNED' ? 'RETURNED' : 'DRAFT';
  if (!existing) mockReports.unshift(report);
  sendJson(res, 200, report);
}

async function handleReportAction(
  req: IncomingMessage,
  res: ServerResponse,
  reportId: string,
  action: string,
): Promise<void> {
  const account = requireUser(req);
  requireIdempotency(req);
  const report = mockReports.find((item) => item.id === reportId);
  if (!report) throw new HttpError(404, 'NOT_FOUND', '日报不存在');
  const body = await readJson(req);
  if (action === 'submit') {
    report.status = 'SUBMITTED';
    report.submittedAt = new Date().toISOString();
  } else if (action === 'review') {
    report.status = 'REVIEWED';
    report.reviewComment = isRecord(body) ? readString(body.comment) : '';
    report.reviewerId = account.id;
    report.reviewedAt = new Date().toISOString();
  } else {
    report.status = 'RETURNED';
    report.returnReason = isRecord(body) ? readString(body.reason) : '';
  }
  sendJson(res, 200, report);
}

export async function handleMockRequest(
  req: IncomingMessage,
  res: ServerResponse,
): Promise<boolean> {
  const url = new URL(req.url ?? '/', 'http://localhost');
  if (!url.pathname.startsWith('/api/') && !url.pathname.startsWith('/admin/')) return false;
  if (url.pathname.startsWith('/admin/')) {
    sendError(res, 503, 'UPSTREAM_UNAVAILABLE', 'mock 模式不提供模型配置，请关闭 VITE_USE_MOCK 并启动 llm-gateway');
    return true;
  }
  try {
    const path = url.pathname;
    if (path === '/api/v1/auth/login' && req.method === 'POST') {
      await handleLogin(req, res);
      return true;
    }
    if (path === '/api/v1/auth/captcha' && req.method === 'GET') {
      handleCaptcha(req, res);
      return true;
    }
    if (path === '/api/v1/auth/refresh' && req.method === 'POST') {
      handleRefresh(req, res);
      return true;
    }
    if (path === '/api/v1/auth/logout' && req.method === 'POST') {
      handleLogout(req, res);
      return true;
    }
    if (path === '/api/v1/auth/me' && req.method === 'GET') {
      handleMe(req, res);
      return true;
    }
    if (path.startsWith('/api/ai/')) {
      requireUser(req);
      throw new HttpError(503, 'UPSTREAM_UNAVAILABLE', 'mock 模式不提供 AI 助手，请关闭 VITE_USE_MOCK 并启动 ai-assistant');
    }
    if (path === '/api/v1/tasks/board' && req.method === 'GET') {
      handleBoard(req, res, url);
      return true;
    }
    if (path === '/api/v1/tasks' && req.method === 'GET') {
      handleTaskList(req, res);
      return true;
    }
    if (path === '/api/v1/tasks' && req.method === 'POST') {
      await handleCreateTask(req, res);
      return true;
    }
    if (path === '/api/v1/users' && req.method === 'GET') {
      handleUsers(req, res);
      return true;
    }
    if (path === '/api/v1/reports' && req.method === 'GET') {
      handleReportList(req, res);
      return true;
    }
    if (path === '/api/v1/reports' && req.method === 'POST') {
      await handleSaveReport(req, res);
      return true;
    }
    const reportAction = path.match(/^\/api\/v1\/reports\/([^/]+)\/(submit|review|return)$/);
    if (reportAction?.[1] && reportAction[2] && req.method === 'POST') {
      await handleReportAction(req, res, decodeURIComponent(reportAction[1]), reportAction[2]);
      return true;
    }
    const detailMatch = path.match(/^\/api\/v1\/tasks\/([^/]+)$/);
    if (detailMatch?.[1] && req.method === 'GET') {
      handleTask(req, res, decodeURIComponent(detailMatch[1]));
      return true;
    }
    if (detailMatch?.[1] && req.method === 'PATCH') {
      await handlePatchTask(req, res, decodeURIComponent(detailMatch[1]));
      return true;
    }
    const blockedMatch = path.match(/^\/api\/v1\/tasks\/([^/]+)\/blocked$/);
    if (blockedMatch?.[1] && req.method === 'POST') {
      await handleBlocked(req, res, decodeURIComponent(blockedMatch[1]));
      return true;
    }
    const dueMatch = path.match(/^\/api\/v1\/tasks\/([^/]+)\/due-changes$/);
    if (dueMatch?.[1] && req.method === 'POST') {
      await handleDueChange(req, res, decodeURIComponent(dueMatch[1]));
      return true;
    }
    const approveMatch = path.match(/^\/api\/v1\/due-changes\/([^/]+)\/approve$/);
    if (approveMatch?.[1] && req.method === 'POST') {
      await handleApproveDue(req, res, decodeURIComponent(approveMatch[1]));
      return true;
    }
    const actionMatch = path.match(/^\/api\/v1\/tasks\/([^/]+)\/actions\/([^/]+)$/);
    if (actionMatch?.[1] && actionMatch[2] && req.method === 'POST') {
      await handleAction(
        req,
        res,
        decodeURIComponent(actionMatch[1]),
        decodeURIComponent(actionMatch[2]),
      );
      return true;
    }
    sendError(res, 404, 'NOT_FOUND', '接口不存在');
  } catch (error) {
    if (error instanceof HttpError) {
      if (!res.headersSent) sendError(res, error.status, error.code, error.message, error.details);
      else if (!res.writableEnded) res.end();
      return true;
    }
    if (!res.headersSent) sendError(res, 500, 'INTERNAL', 'mock 服务异常');
  }
  return true;
}
