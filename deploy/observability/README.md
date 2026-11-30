# deploy/observability

本地和演示用的观测配置。不是生产部署，也还没有在真实 Prometheus、Grafana、Tempo、Loki 上跑过。

配置从 [`docs/observability/效能度量与可观测性设计.md`](../../docs/observability/效能度量与可观测性设计.md) 抽出：告警规则来自 §5.3，看板指标和面板来自 §4.2、§4.3，Collector 来自 §3.1、§3.5、§3.6、§3.7。SQL、PromQL 和告警都没有在真实环境里验证过。看板是 starter，导入后要自己选数据源。

这里没有密钥。Compose 里如果以后要加 Tempo、Loki、Prometheus、Grafana，沿用仓库其他演示配置的占位口令，不要写真实 API Key。

## 文件

| 文件 | 作用 |
|---|---|
| `prometheus/rules/ai-slo.yml` | §5.3 规则组 `ai-slo`：可用性燃烧速率、首字/端到端延迟、超时、工具错误、护栏 |
| `prometheus/rules/llm-gateway.yml` | 规则组 `llm-gateway`：DeepSeek 上游、模型设置、预算池、单次成本、身份不一致 |
| `prometheus/rules/security-isolation.yml` | 规则组 `security-isolation`：RAG 二次校验、缓存跨用户、简化模式提示、RLS、审计链 |
| `prometheus/rules/async-and-jobs.yml` | 规则组 `async-and-jobs`：队列积压、死信、Outbox、周/月报、对账 |
| `grafana/business-efficiency.json` | 业务效能看板。PostgreSQL 汇总表为主，逾期在途、WIP、对账差异用 Prometheus |
| `grafana/ai-runtime.json` | AI 运行看板。以 Prometheus 为主；满意度、索引版本、灰度采纳率读 PostgreSQL |
| `grafana/cost.json` | 成本看板。费用和配额用 Prometheus；部门、Prompt 版本、Top trace、模型设置版本对比读 PostgreSQL |
| `otel-collector.yaml` | 演示用 Collector：OTLP 接收、属性脱敏、尾部采样、spanmetrics，导出到 Tempo / Prometheus / Loki |

告警文件里的规则名、表达式、labels、annotations 与 §5.3 一致，没有另加告警。`promtool check rules`（Prometheus 2.55.1）能通过语法检查。`otelcol-contrib` 0.166.0 的 `validate` 能加载 Collector 配置。这两项都只是静态检查，没有在真实指标、链路或日志上跑过。

## 看板

三份 JSON 按 Grafana 10+ 的 dashboard schema（`schemaVersion` 39）编写，可以导入。导入后在看板顶部选择数据源：

- Prometheus
- PostgreSQL（插件 `grafana-postgresql-datasource`），库里需要设计文档里的 `biz` / `obs` 表；这些表现在还没有落地

业务效能看板的租户变量是隐藏常量 `1`，正式环境应从登录态注入。部门、周期来自文档 §4.3。基线延期率和当前延期率分成两张卡片，因为当前口径的列只在 `obs.metric_daily_user`。

以下内容文档写了面板，但 §4.2 没有对应的 Prometheus 指标，所以改读库表，而不是新造指标名：

- 检索索引版本：`obs.ai_span.index_version`
- NLQ 满意度：`obs.ai_feedback.rating` 连接 `obs.ai_trace`
- 灰度采纳率和单次成本：`obs.metric_ai_daily.release_channel`
- 按部门、Prompt 版本、模型设置版本的费用：`obs.metric_ai_daily`、`obs.llm_usage`
- Top 10 高成本 trace / 任务：`obs.llm_usage`、`obs.task_ai_cost`（`trace_id`、`task_id` 只出现在这里，不进 Prometheus 标签）

错误 trace 不要做成 Prometheus 标签。到 Tempo 用 TraceQL `{ status = error }` 查，或用告警和前端提示里的 `trace_id`。

## Collector

`otel-collector.yaml` 给 `otelcol-contrib` 用（核心发行版没有 `tail_sampling`、`spanmetrics`、`transform`、`filelog`）。按本地 Compose 的主机名来写，不是 Kubernetes：

- 应用把 OTLP 打到 `4317`（gRPC）或 `4318`（HTTP）
- Trace 发到 `tempo:4317`
- 指标暴露在 `8889`，给 Prometheus 抓
- 日志发到 `http://loki:3100/otlp`
- 可选的 JSON 日志目录：`/var/log/tpm/*.log`

采样在 Collector 里做。SDK 请用 `parentbased_always_on`，否则 §3.7 的比例不成立。spanmetrics 在尾部采样之前计算。

尾部采样对应 §3.7：错误 trace 100%，耗时超过 §5.1 的 P95 100%，`tpm.feature` 为 AI 功能的 trace 30%，普通业务 5%，`release_channel` / `tpm.release_channel` 为 `canary` 或 `shadow` 的 100%。慢 trace 按功能拆开，避免用业务接口的 300ms 把正常的 AI 耗时全部留样。`RISK_ALERT`、`EMBEDDING`、`EVAL` 在 §5.1 没有单独的完整结果 P95，不另设慢阈值。

`tpm.user_id` 留在发往 Tempo 的 trace 上。spanmetrics 和 OTLP 指标在导出前会删掉 `user_id`、`task_id`、`trace_id` 以及姓名类属性，避免它们变成 Prometheus 标签。Prompt 全文、补全全文和 Authorization 会从 span 上删掉。日志正文里的 `user_id`、`trace_id` 保留，供 Loki 按内容查询；Loki 索引标签仍应只留 `service`、`env`、`level`、`namespace`（§3.6），这要在 Loki 侧收紧，Collector 只保证这些高基数属性不进 resource。

本目录没有把 Tempo、Loki、Prometheus、Grafana 写进 `deploy/docker-compose.yml`。上面的主机名是给以后的演示 Compose 用的。
