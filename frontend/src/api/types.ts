export type TaskStatus = 'TODO' | 'IN_PROGRESS' | 'PENDING_ACCEPT' | 'DONE' | 'CLOSED';
export type Priority = 'P0' | 'P1' | 'P2' | 'P3';
export type TaskAction = 'start' | 'submit' | 'accept' | 'reject' | 'reopen' | 'close';
export type DueReasonType =
  | 'REQUIREMENT_CHANGE'
  | 'DELAY'
  | 'DEPENDENCY_BLOCKED'
  | 'UNDERESTIMATED'
  | 'OTHER';
export type ReportStatus = 'DRAFT' | 'SUBMITTED' | 'REVIEWED' | 'RETURNED';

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

export interface DirectoryUser {
  id: string;
  name: string;
  deptId: string;
  status: string;
  roles: string[];
  platformAdmin: boolean;
}

export interface PageResponse<T> {
  items: T[];
  total: number;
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
  reason?: string;
  closeReason?: string;
}

export interface TaskWritePayload {
  title: string;
  description?: string;
  priority?: Priority;
  assigneeId: string;
  dueDate: string;
  parentId?: string | null;
  estimateHours?: number | null;
  participantIds?: string[];
  version?: number;
}

export interface BlockedPayload {
  version: number;
  blocked: boolean;
  reason: string;
  dependencyTaskIds: string[];
}

export interface DueChangePayload {
  newDueDate: string;
  reasonType: DueReasonType;
  reason?: string;
  version?: number;
}

export interface DueChangeDecisionPayload {
  approved?: boolean;
  reason?: string;
}

export interface DueChangeResult {
  id: string;
  taskId: string;
  oldDueDate: string;
  newDueDate: string;
  reasonType: string;
  reason: string | null;
  applicantId: string;
  approverId: string | null;
  status: string;
  resetsBaseline: boolean;
}

export interface ReportItem {
  id?: string;
  taskId: string | null;
  content: string;
  hours: number;
}

export interface ReportRecord {
  id: string;
  userId: string;
  deptId: string;
  reportDate: string;
  status: ReportStatus | string;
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
  items: ReportItem[];
}

export interface ReportWritePayload {
  reportDate: string;
  problems?: string;
  tomorrowPlan?: string;
  source?: string;
  aiDraftId?: string;
  items: Array<{
    taskId?: string | null;
    content: string;
    hours: number;
  }>;
}

export interface CaptchaResult {
  captchaId: string;
  imageSvg: string;
}

export interface AiCapabilities {
  features: string[];
  degraded: boolean;
  gatewayMode: string;
  businessMode: string;
}

export interface AiDraftView {
  id: string;
  feature: string;
  status: string;
  content: unknown;
  version: number;
  expiresAt: string;
  ignored: boolean;
  traceId: string;
  warnings?: unknown;
  mode?: string;
  degradeReason?: string;
}

export interface DecomposeSubtask {
  index: number;
  title: string;
  description?: string;
  estimateHours: number;
  priority: Priority;
  dependsOn: number[];
  acceptance: string;
}

export interface DecomposePayload {
  needMoreInfo: boolean;
  questions?: string[];
  subtasks: DecomposeSubtask[];
  references: string[];
  notes: string;
}

export interface DailyDraftPayload {
  done: Array<{ text: string; refs: string[] }>;
  inProgress: Array<{ text: string; refs: string[] }>;
  blockers: Array<{ text: string; refs: string[] }>;
  planTomorrow: Array<{ text: string; taskRef?: string; suggested: boolean }>;
  hours: Array<{ taskRef: string; value: number; needsConfirm: boolean }>;
  summary: string;
}

export interface ModelTier {
  model: string;
  thinking: boolean;
}

export interface ModelSettingsView {
  model_config_version: number;
  routing_version: string;
  tiers: Record<string, ModelTier>;
  call_mode: string;
  base_url_allowlist: string[];
}

export interface CredentialView {
  credential_id: number | string;
  tenant_id: number | null;
  base_url: string;
  key_mask: string | null;
  status: string;
  platform_default: boolean;
  model_config_version: number;
  verified_at: string | null;
  updated_by: number | string | null;
}
