# 链路埋点规范（草案）

业务代码按这份约定打点。指标名字、采样比例和属性名以《效能度量与可观测性设计》第 3 章、第 4 章为准，Collector 的演示配置在 `deploy/observability/`。本文不改那些文件。

费用、采纳、状态事件全量写 PostgreSQL，不靠采样。Tempo 里的链路可以采样。Java 服务挂 OpenTelemetry Java agent，业务步骤再用 API 手建 span。前端把 `traceparent` 传到网关，网关把 `trace_id` 放进响应头 `X-Trace-Id`。

## 1. Span 名字

名字用小写点和动作，不用中文，也不要把任务标题编进名字。

| 名字 | 谁打 | 说明 |
|---|---|---|
| `ai.agent.run` | AI 服务 | 一次功能调用的根 span，`feature` 取 `DECOMPOSE` 等码 |
| `llm.chat` | LLM 网关，AI 服务侧引用同一个 `gateway_request_id` | 一次模型调用 |
| `tool.<工具名>` | AI 服务 | 例如 `tool.get_task`、`tool.query_metric` |
| `retrieval.hybrid` | 检索 | 下面可以再挂 `vector`、`fulltext`、`rerank` |
| `guardrail.schema_validate`、`guardrail.authz_check` | AI 服务 | 校验 |
| `outbox.publish <事件名>` | Outbox Relay | 生产者 span，用 link 指向原来的 trace，不把一批消息挂成父子 |
| `job.weekly_report` | 调度 | 一次周报的根 span，每个部门的消息接在它下面 |
| `metrics.query` | 统计服务 | 查指标。涉及个人明细时带 `tpm.perf_view.grant_id` |

HTTP、JDBC、Redis、RabbitMQ 由 Java agent 按它自己的规范命名，业务代码不要再包一层同名 span。

## 2. 必填属性

统一前缀 `tpm.`。模型 token 用 OpenTelemetry GenAI 的属性名。没有值就不要写空字符串占位，数值类用 0，降级原因没有就省略该属性。

每次手建的业务 span 都要有：

| 属性 | 取值 |
|---|---|
| `tpm.tenant_id` | 租户 ID |
| `tpm.task_id` | 业务任务 ID。拆解记父任务。没有任务则省略。只留在链路上，不进 Prometheus |
| `tpm.feature` | `DECOMPOSE`、`DAILY_REPORT`、`RISK_ALERT`、`EFFICIENCY_REPORT`、`NLQ`、`EMBEDDING`、`EVAL` |
| `tpm.prompt.version` | 例如 `decompose@v1`。版本一旦发布就不再改文件 |
| `tpm.span_type` | `llm`、`tool`、`retrieval`、`guardrail`、`draft`、`mq`、`http` |

模型调用再加：

| 属性 | 取值 |
|---|---|
| `gen_ai.request.model`、`gen_ai.response.model` | 只写「对话模型」或「推理模型」。不写网关配置里的具体型号 |
| `tpm.credential_id` | `llmgw.model_credential` 的行 ID。不写 Key |
| `tpm.llm.degrade_reason` | 没有降级就省略。有降级时用设计文档 §2.4 的枚举 |
| `tpm.llm.repair_retries` | 0 或 1 |
| `gen_ai.usage.input_tokens`、`gen_ai.usage.output_tokens` | 网关从上游 `usage` 读到的数。输出含思考 token |
| `tpm.llm.cost_cny` | 这次调用的费用，人民币元，以 `llm_usage.cost` 为准 |

库表和 Prometheus 用的逻辑名短码，和界面上的两个中文名是一一对应的：

| 界面、span 上的模型名 | `llm_usage.logical_model` | Prometheus 的 `logical_model` 或 `model` 标签 |
|---|---|---|
| 对话模型 | `CHAT` | `chat` |
| 推理模型 | `REASONER` | `reasoner` |

Embedding 和规则模板没有中文产品名。库里写 `EMBEDDING`、`RULE_TEMPLATE`，Prometheus 写 `embedding`、`rule_template`。具体型号只放 `llm_usage.actual_model`。设计 §4.2 还有一个例外：`llmgw_requests_total` 带 `actual_model` 标签，取值来自网关配置，不能是用户输入的自由文本。span 上仍然只写「对话模型」或「推理模型」。

真实模型是否成功，不看一个叫 `mode` 的字段。表上没有这列。一次网关调用算真实成功，当且仅当：`is_replay = false`，`degrade_reason` 为空，`status = OK`。视图 `obs.v_llm_real_model_call` 的 `real_model_ok` 就是这个判断。AI 服务的计数器 `ai_real_model_requests_total` 用三个结果：`real_ok`、`degraded_ok`、`failed`。一次 trace 里有多次网关调用时，设计没有写以哪一次为准；现在的视图按网关每一行计算。

工具 span 只加 `gen_ai.tool.name`、`tpm.tool.http_status`、`tpm.tool.rows`。参数记哈希，不记明文。检索 span 用设计 §3.5 里的 `tpm.retrieval.*`。`tpm.user_id` 可以放在链路和日志里，方便排障，不能当指标标签。

`baggage` 只放 `tenant_id` 和 `feature`，不放姓名和令牌。

## 3. 指标名和标签

名字以设计 §4.2 为准，这里不另起一套。前缀：业务 `tpm_`，AI 服务 `ai_`，网关 `llmgw_`，作业 `tpm_job_`，观测自身 `obs_`。

和这条链路直接相关、容易打错标签的有：

| 指标 | 标签 |
|---|---|
| `tpm_task_transitions_total` | `tenant`，`from`，`to` |
| `tpm_task_transition_rejected_total` | `tenant`，`reason` |
| `tpm_task_overdue_open`、`tpm_task_wip` | `tenant`，`dept` |
| `ai_requests_total` | `tenant`，`feature`，`status`，`error_code`，`degraded`，`channel` |
| `ai_real_model_requests_total` | `feature`，`outcome`（`real_ok` / `degraded_ok` / `failed`） |
| `llmgw_requests_total` | `tenant`，`feature`，`logical_model`，`actual_model`，`status`，`cache_hit` |
| `llmgw_tokens_total` | `tenant`，`feature`，`model`，`type`（`cache_hit` / `cache_miss` / `output`） |
| `llmgw_cost_cny_total` | `tenant`，`feature`，`model`，`pool`（`manual` / `scheduled`） |
| `llmgw_repair_retries_total` | `feature`，`logical_model`，`kind`，`result` |
| `ai_tool_calls_total` | `tool`，`status`，`error_code` |
| `ai_online_eval_total` | `feature`，`result`，`personal_metrics` |
| `ai_online_eval_reason_code_total` | `feature`，`reason_code` |

`reason_code` 只能是 `eval/scorers/judge_codes.py` 里该功能的固定码。枚举外的丢掉，并给 `ai_online_eval_invalid_reason_code_total` 加 1，不要把原始文本当成标签。

允许的标签就是设计 §4.1 那一组：`tenant`、`dept`（只给业务 Gauge）、`feature`、`model`、`prompt_version`、`tool`、`status`、`error_code`、`channel`、`job`。租户数超过 200 以后，`tenant` 不再当标签，只在库里统计。

禁止当标签的：`user_id`、`task_id`、`trace_id`、姓名、任何自由文本。`credential_id` 也不当标签。Collector 在把 span 收成 Prometheus 指标之前，去掉 `user_id`、`task_id`、`trace_id` 和姓名类属性。`tpm.user_id` 仍可留在发往 Tempo 的链路上。

回放调用不进采纳率、成本、前缀缓存这些线上指标，只打 `llmgw_replay_requests_total`。

## 4. 日志和 trace_id

Logback 打 JSON。Java agent 把 `trace_id`、`span_id` 放进 MDC，应用再放 `tenant_id`、`user_id`、`feature`。错误日志要有 `error_code`。

```json
{
  "ts": "2026-11-30T10:00:00.000+08:00",
  "level": "ERROR",
  "service": "ai-assistant",
  "env": "prod",
  "trace_id": "<32位小写十六进制>",
  "span_id": "<16位小写十六进制>",
  "tenant_id": 0,
  "user_id": 0,
  "feature": "DECOMPOSE",
  "event": "tool.call.failed",
  "tool": "get_task",
  "error_code": "TOOL_TIMEOUT",
  "duration_ms": 0,
  "msg": "工具调用超时"
}
```

上面的 0 只是占位，不是某个真实租户。Loki 的索引标签只用 `service`、`env`、`level`、`namespace`。`trace_id` 放在日志正文里，用来和 Tempo 互跳。审计日志不进 Loki，进 `audit.audit_log`。

## 5. 采样

SDK 用 `parentbased_always_on`。尾部采样在 Collector 里做，`spanmetrics` 在采样之前计算。比例按设计 §3.7 和 `deploy/observability/README.md`：

| 数据 | 做法 |
|---|---|
| 错误 trace | 100% 留下 |
| 慢于该功能 P95 阈值的 trace | 100% 留下。阈值用设计 §5.1。`RISK_ALERT`、`EMBEDDING`、`EVAL` 没有单独的完整结果 P95，不为它们再设一个慢阈值 |
| `feature` 属于 AI 功能的 trace | 30% |
| 普通业务请求 | 5% |
| `release_channel` 为 `canary` 或 `shadow` | 100% |
| `ai_trace`、`ai_span`、`llm_usage` | 100% 写库 |
| Prometheus 指标 | 不采样 |
| 前端埋点 `ui.ai_result_rendered`、`ui.simplified_mode_shown` | 走 `POST /api/obs/events` 进 `obs.biz_event`，不按链路比例丢 |

## 6. 禁止进入链路和日志的内容

安全分级里，绩效类数据禁止进日志和链路。下面这些既不要写成 span 属性，也不要打进日志：

- API Key 的明文、密文、指纹。审计可以另记末 4 位，用来辨认是哪一把；末 4 位也不进链路、日志、指标和观测表
- `Authorization`、访问令牌、刷新令牌、委托令牌、密码
- 提示词原文、模型输出原文、工具参数明文、检索到的正文
- 绩效数字和个人明细：个人完成率、延期率、饱和度、主管点评、日报里的问题
- 姓名、手机号、邮箱。发给外部模型之前由网关替换；链路里不要回写原文
- 任务描述、评论正文、日报正文
- 线上评审的输入、输出、理由、摘要、引用。评审只在内存里打分，库里只留 `obs.online_eval_score` 的分数和固定原因码

`user_id` 可以出现在链路属性和日志字段里，但不能做 Prometheus 标签，也不能做 Loki 索引标签。

Key 的口径已经定了：审计可以记末 4 位，用来辨认是哪一把。明文、密文和指纹不进日志，也不进审计。链路、指标和 `obs` 表不存 Key 的任何部分，只用 `credential_id`。

## 7. 保留期（当前单机）

当前这台机器还没有单独的链路磁盘，热数据按下面留。这是本次单机口径，和设计 §2.8 的生产留存不是同一套数。

| 数据 | 当前单机 | 设计文档里的写法 |
|---|---|---|
| Prometheus 指标热数据、Tempo 链路热数据 | 15 天 | Tempo 在 §2.8 写成 14 天。Prometheus 保留天数设计没有单写 |
| 应用日志 | 14 天 | §2.8 也是 14 天 |
| 审计 | 留在 PostgreSQL | 在线 180 天，归档后共 1 年 |
| 效能日汇总、周汇总、部门汇总、费用汇总 | 留在 PostgreSQL | 个人汇总 13 个月，部门汇总 3 年 |
| 180 天全量链路 | 等有单独磁盘再按设计恢复 | `ai_span`、`ai_trace`、`llm_usage` 在库里保留 180 天；Tempo 热数据不是 180 天 |

单机上先保证审计和效能汇总还在 PostgreSQL 里。不要为了凑 180 天把链路热数据撑满磁盘。磁盘到位之后，再按 §2.8 把全量链路留到 180 天。

## 8. Java 示例

Spring Boot 进程加上 OpenTelemetry Java agent。手建 span 只包业务步骤。下面是一次模型调用要带的属性，费用以网关落库的那一行为准。

```java
Span span = tracer.spanBuilder("llm.chat")
        .setAttribute("tpm.span_type", "llm")
        .setAttribute("tpm.tenant_id", ctx.tenantId())
        .setAttribute("tpm.task_id", ctx.taskId())
        .setAttribute("tpm.feature", ctx.feature())
        .setAttribute("tpm.prompt.version", ctx.promptVersion())
        .setAttribute("gen_ai.request.model", "对话模型")
        .setAttribute("tpm.credential_id", usage.credentialId())
        .setAttribute("tpm.llm.repair_retries", usage.repairRetries())
        .setAttribute("gen_ai.usage.input_tokens", usage.inputTokens())
        .setAttribute("gen_ai.usage.output_tokens", usage.outputTokens())
        .setAttribute("tpm.llm.cost_cny", usage.costCny())
        .startSpan();
if (usage.degradeReason() != null) {
    span.setAttribute("tpm.llm.degrade_reason", usage.degradeReason());
}
try (Scope scope = span.makeCurrent()) {
    return callGateway();
} catch (Exception ex) {
    span.recordException(ex);
    span.setStatus(StatusCode.ERROR, ex.getClass().getSimpleName());
    throw ex;
} finally {
    span.end();
}
```

不要把提示词、Key、令牌放进 `setAttribute` 或 `recordException` 的消息。`repairRetries` 只可能是 0 或 1。工具调用用 `tool.` 加工具名，参数先做 SHA-256，再写入库表的 `tool_args_hash`。

租户上下文在事务开始时执行 `SET LOCAL app.tenant_id = ?`。RLS 使用 `current_setting('app.tenant_id')`，不带 `missing_ok`。连接池取到的新连接如果没设过这个参数，查询会失败。

## 9. 前端示例

前端沿用已有的 `traceparent`，或用 OpenTelemetry JS 生成。错误提示里展示响应头 `X-Trace-Id`。埋点 body 只有事件名、幂等 ID、`trace_id` 和 `feature`。

```javascript
export async function reportAiResult(traceId, feature, degraded) {
  const base = { trace_id: traceId, feature };
  await postEvent({ event_id: nextId(), event_type: "ui.ai_result_rendered", ...base });
  if (degraded) {
    showSimplifiedBanner();
    await postEvent({ event_id: nextId(), event_type: "ui.simplified_mode_shown", ...base });
  }
}

function postEvent(event) {
  return fetch("/api/obs/events", {
    method: "POST",
    headers: { "Content-Type": "application/json", traceparent: currentTraceparent() },
    body: JSON.stringify({ events: [event] }),
  });
}
```

`postEvent` 的 body 里不要放提示词、模型输出、绩效数字、姓名和 Key。AI 生成的 Markdown 先做 DOMPurify 再渲染。访问令牌放内存，不写进 localStorage，也不写进埋点。

## 10. 需要确认的点

1. Prometheus 标签继续用小写 `chat` / `reasoner`，span 用「对话模型」/「推理模型」，库里用 `CHAT` / `REASONER`。三套都来自现有文档，需要 AI 工程师确认实现时按这张对照表，而不是再引入具体型号。
2. `llmgw_requests_total` 的 `actual_model` 标签是否保留。设计 §4.2 有这一个标签。span 上不写具体型号。
3. 一次 trace 多次网关调用时，A17 以网关每一行计算，还是以 trace 上“是否出现过降级”计算。当前视图 `obs.v_llm_real_model_call` 按行算。
4. `degrade_reason` 要不要加上 `PRIMARY_ERROR`、`PRIMARY_TIMEOUT`、`LATENCY`。CHECK 仍是可观测性设计 §2.4 的十个码。PR #6 的网关代码（`DegradationChain`、`RoutePlan`、`UpstreamCallException`）写出的是 `RETRY_EXHAUSTED`、`FAST_MODEL`、`BACKUP_MODEL`、`UPSTREAM_AUTH`、`UPSTREAM_BALANCE`、`KEY_REVOKED`，没有那三个码，所以这次不加进 CHECK。
5. 检索模式要不要加上 `FTS_ONLY`。CHECK 仍是 `vector`、`fulltext`、`hybrid`、`rerank`。PR #6 的网关没有检索降级，也没有写出 `FTS_ONLY`（Embedding 在该 PR 里延后），所以这次不加。
6. 单机 15 天热数据和设计里 Tempo 14 天、库内链路 180 天怎么衔接。磁盘到位前，全量链路按第 7 节先不恢复。

已定：审计可以记 Key 末 4 位。明文、密文、指纹不进日志和审计。链路、指标和观测表只用 `credential_id`。
