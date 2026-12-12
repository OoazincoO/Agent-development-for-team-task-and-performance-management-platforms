# AI 助手服务对外契约（骨架 v1）

本文给还没落地的 `backend/` 和 `llm-gateway/` 用。路径以各服务自己的根地址为起点。AI 助手不直连业务库，也不读取 `llmgw.model_credential`。

## 1. AI 助手已经提供

前缀 `/api/ai/v1`。认证是用户 JWT。响应头带 `X-Trace-Id`。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/split` | 任务拆解，`Accept: text/event-stream` |
| POST | `/daily-report/draft` | 日报草稿，SSE |
| GET | `/drafts/{id}` | 草稿详情。其他租户或其他用户返回 404 |
| POST | `/drafts/{id}/confirm` | 确认。body：`draftVersion`、可选 `content` |
| POST | `/drafts/{id}/discard` | 丢弃，204 |
| POST | `/drafts/{id}/revert` | 撤销 AI 创建的子任务 |
| GET | `/capabilities` | 当前可演示的功能与网关/业务客户端模式 |

拆解请求：`{"taskId":1001}` 或 `{"title":"...","description":"..."}`（标题加描述至少 20 字）。

日报请求：`{"date":"2026-11-30"}`，缺省为上海时区当天。

SSE 事件：`status`、`item`、`done`、`error`。修复时追加 `event: status` / `data: {"status":"repairing"}`。降级成功时 `done` 带 `mode: "SIMPLIFIED"` 和 `degradeReason`（`QUOTA_90`、`QUOTA_100`、`MODEL_UNAVAILABLE`、`TIMEOUT`）。trace 表不存 `mode`。

硬超时：拆解 30 秒、日报 15 秒；流式两段之间空闲 5 秒中断。错误码包括 `FORBIDDEN_SCOPE`、`PERSONAL_ACCESS_REQUIRED`、`SAMPLE_SUPPRESSED`、`UNGROUNDED_NUMBER`、`SCHEMA_INVALID`、`INPUT_TOO_SHORT`、`DRAFT_EXPIRED`、`DRAFT_CONFLICT`、`UNDO_NOT_ALLOWED`、`TIMEOUT_IDLE`、`TIMEOUT_TOTAL`。`REPAIR_EXHAUSTED` 对前端呈现为 `SCHEMA_INVALID`。

本地演示用 HS256 令牌（`local` / `test`）。生产必须换成认证服务签发的 RS256，本服务拒绝在其他 profile 使用示例密钥。

## 2. 需要 llm-gateway 提供

AI 服务只传逻辑名 `对话模型` / `推理模型`，请求体 `model` 固定为 `feature-default`。不要让调用方指定具体型号。

| 方法 | 路径 | 用途 |
|---|---|---|
| POST | `/v1/chat/completions` | OpenAI 兼容，`stream=true`，`response_format.type=json_object` |
| POST | `/v1/chat/completions/repair` | 业务规则失败后的一次修复 |

请求头：`Authorization`（委托令牌）、`traceparent`、`X-AI-Feature`（`DECOMPOSE` / `DAILY_REPORT`）、`X-Prompt-Version`、`X-Data-Scope-Hash`、`X-Sensitivity: NORMAL`、`X-User-Action`、`X-Priority`。

`metadata`（网关读取后剥离，不转发给模型）：`schema_id`、`logical_model`、`untrusted_blocks`、`biz_task_id`、`allow_tools`、`pseudonymized`。拆解和日报的 `allow_tools` 为空。

响应头：`X-Gateway-Request-Id`、`X-Model-Final`、`X-Degraded`、`X-Degrade-Tier`、`X-Degrade-Reason`、`X-Config-Version`、`X-Cache-Hit`、`X-Cost-Cny`、`X-Call-Mode`。

`X-Model-Final` 可以是 `chat:<配置中的模型名>`、`reasoner:<配置中的模型名>` 或 `RULE_TEMPLATE`。AI 服务只把档位收成逻辑名后写入 trace，具体型号不落库。

流式尾事件：

```text
event: gateway
data: {"schema_valid":true,"repair_retries":0,"repair_kind":null,"usage":{"prompt_cache_hit_tokens":0,"prompt_cache_miss_tokens":0,"completion_tokens":0}}
```

修复中可以先发 `{"repairing":true}`。修复重试与 Schema 修复合计不超过 1 次。

修复请求体只有这些字段，不带模型原文：

```json
{"gateway_request_id":"...","trace_id":"...","feature":"DECOMPOSE","violations":[{"code":"DEP_CYCLE","path":"subtasks.dependsOn"}]}
```

`violations` 最多 5 条。次数用尽返回 HTTP 422，`code` 为 `REPAIR_EXHAUSTED` 或 `SCHEMA_INVALID`。

预算耗尽返回 HTTP 429，`code` 为 `BUDGET_EXHAUSTED`，并带 `X-Degrade-Tier: RULE_TEMPLATE`、`X-Degrade-Reason: QUOTA_100`。AI 服务渲染规则模板，SSE 标记简化模式。

## 3. 需要 backend 提供

委托令牌交换（认证服务，RFC 8693 风格）：

`POST /api/v1/auth/token-exchange`

- 生成阶段：只读 scope，`task:read`（日报再加 `report:read`），5 分钟，`act=ai-assistant`，绑定 `trace_id` 和 `tenant_id`。
- 确认阶段：只换写 scope，`task:write` 或 `report:write`，60 秒。不复用只读令牌。

只读接口（带委托令牌，业务侧再做 RBAC + RLS）：

| 工具 | 方法 | 路径 |
|---|---|---|
| `get_task` | GET | `/api/v1/tasks/{id}` |
| `search_tasks` | GET | `/api/v1/tasks?status=` |
| `get_my_day_activity` | GET | `/api/v1/me/day-activity?date=` |

无权与不存在统一 404。显式范围越权返回 403，体里的 `code` 用 `FORBIDDEN_SCOPE`。超管查个人明细但没有 24 小时授权时返回 `PERSONAL_ACCESS_REQUIRED`。比率样本不足时返回 `suppressed=true`，不要给数值。

确认后的写入必须认 `Idempotency-Key`。键的格式是 `draft:{draftId}:v1`，撤销用 `draft:{draftId}:undo`。重复键返回第一次的结果。

| 草稿 | 方法 | 路径 | 要点 |
|---|---|---|---|
| 子任务 | POST | `/api/v1/tasks/{parentId}/subtasks:batch` | `source=AI_SPLIT`，`aiTraceId`，`draftId`，响应 `{"ids":[...]}` |
| 日报 | PUT | `/api/v1/reports/{date}/draft` | 只写日报草稿，不代提交。`source=AI_DRAFT` |
| 撤销 | POST | `/api/v1/tasks:batch-close` | `close_reason=CANCELLED`。任务状态码用 `PENDING_ACCEPT`，`CLOSED` 只从未完成状态进入。已被他人修改时拒绝 |

个人查看授权仍由业务服务持有 `biz.perf_view_grant`。AI 服务当前用进程内 Mock 判定，后端落地后改为查询接口。

## 4. 本服务自己的表

Flyway 建在 `ai` 与 `obs` schema，应用角色 `ai_rw`（`NOBYPASSRLS`）。RLS 使用 `current_setting('app.tenant_id')`，未设置租户时查询直接报错。

`ai.draft.status` 使用工具层设计 §5.1：`PENDING`、`CONFIRMED`、`MODIFIED`、`DISCARDED`、`EXPIRED`、`COMMIT_FAILED`、`REVERTED`。有效期 7 天。创建满 24 小时仍未处理时，草稿仍可操作，指标 outcome 记 `IGNORED`。

正文以 AES-GCM 包在 `content` JSON 里，默认不存模型输入输出原文。`obs.ai_trace` / `obs.ai_span` / `obs.llm_usage` 由可观测迁移 V102 定义，本服务不建这些表。trace 只写 V102 已有列：`model_final` 用 `CHAT` / `REASONER` / `RULE_TEMPLATE`，`repair_retries`、`repair_kind`、`degrade_reason`、`logical_model`、`input_hash` 写在 `obs.llm_usage`。没有 `mode` 列，也不记 Key 或 Key 指纹。

AI outbox 事件发布到交换机 `biz.events`，路由键 `ai.draft.*`。

`ai_rw` 是本服务的登录角色（`NOBYPASSRLS`），只读写 `ai` schema。`ai_ro` 是安全迁移中的只读角色，本服务不使用。`ai_job` 是 `NOLOGIN` 且 `NOBYPASSRLS` 的调度角色，只有它可以执行 `ai.expire_due_drafts()`。

相似任务检索（`search_similar_tasks`）本期是进程内样例，不是 pgvector。RAG 表留到下一阶段。
