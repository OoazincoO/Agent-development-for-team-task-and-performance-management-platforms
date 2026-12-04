# 度量库迁移草稿

这里是 Flyway 风格的 SQL 草稿，给效能度量用。Flyway 不会扫描这个目录。本轮不改 `backend/`，也不改已有设计文档。

依据是 `docs/observability/效能度量与可观测性设计.md`。状态机说明在 `docs/observability/task-state-machine.md`，埋点约定在 `docs/observability/tracing-conventions.md`。

## 文件

| 文件 | 内容 |
|---|---|
| `roles.sql` | 一次性角色：`obs_owner`、`tpm_app`、`obs_etl`、`obs_ops`。不设口令 |
| `V100__task_state_events.sql` | `obs.biz_event`，按月分区，租户 RLS |
| `V101__metrics_aggregates.sql` | 租户工作日历、个人/部门的日汇总和周汇总、AI 日/周汇总、任务累计成本、跨租户费用 |
| `V102__llm_observability.sql` | `llm_usage`、`ai_trace`、`ai_span`、线上评审分数、用户反馈 |
| `V103__price_band_and_calendar.sql` | 价目、`obs.price_band_rule`、`obs.cn_workday_calendar`、配额，并把表属主改成 `obs_owner` |

版本从 100 起。底座迁移目录是 `backend/src/main/resources/db/migration`，V1 到 V99 留给底座（账号、组织、任务、`biz.task_transition`、`biz.task_due_change`、Outbox、审计）。

## 谁在什么时候把它移进后端

等架构师的底座 PR 合入 `main` 之后，由效能度量与可观测性工程师把 `V100` 到 `V103` 原样移到 `backend/src/main/resources/db/migration`，再提一个 PR 给架构师评审。底座还没合入之前，不要把这些文件拷进 `backend/`。

移入时注意：

1. 先让数据库管理员执行 `roles.sql`。`CREATE ROLE` 不能放在 Flyway 的事务里。登录账号不要写进仓库，需要看费用的人再 `GRANT obs_ops`。
2. 若 `V100` 已经被占用，只改版本号，不改表结构，并在 PR 里写明新版本号。
3. 移入前再看两份说明文末还留着的待确认项。待验收码、历史表名、交换机名已经定了，统计 SQL 按 `PENDING_ACCEPT`、`biz.task_transition`、`biz.task_due_change`、`biz.events` 写。
4. 移入之后由后端 CI 在 PostgreSQL 16 上执行。不要手工改库。

`roles.sql` 留在本目录，不移入 Flyway。

## 执行顺序

在空库上用 psql 执行（`roles.sql` 里有 `\gexec`，需要 psql）：

```text
psql -d <库名> -f db/migration-drafts/roles.sql
psql -d <库名> -f db/migration-drafts/V100__task_state_events.sql
psql -d <库名> -f db/migration-drafts/V101__metrics_aggregates.sql
psql -d <库名> -f db/migration-drafts/V102__llm_observability.sql
psql -d <库名> -f db/migration-drafts/V103__price_band_and_calendar.sql
```

应用连接使用 `tpm_app`，不要用超级用户。每个事务开始时执行：

```sql
SET LOCAL app.tenant_id = '<租户ID>';
```

RLS 策略是 `tenant_id = current_setting('app.tenant_id')::bigint`，没有 `missing_ok`，并且 `FORCE ROW LEVEL SECURITY`。新连接如果从没设过 `app.tenant_id`，查询会因参数不存在而失败。设过再 `RESET` 之后，当前会话里这个参数会变成空字符串，转换 `bigint` 同样失败，但 SQLSTATE 不是 42704。安全告警盯的是 42704。连接池请在归还连接时清掉租户，或者每次取出都重新 `SET LOCAL`。

## 哪些表没有 tenant_id

设计把下面几张定为平台级，草稿按设计不开租户 RLS：

| 表 | 原因 |
|---|---|
| `obs.cn_workday_calendar` | 全国工作日历，峰谷计价用 |
| `obs.price_band_rule` | 峰谷时段，平台一套 |
| `obs.model_price` | 价目，按模型和生效时间，不按租户 |
| `obs.ops_cost_daily` | 跨租户费用。只有 `obs_etl` 可写，`obs_ops` 可读。业务角色 `tpm_app` 没有权限 |

其余业务表都有 `tenant_id`、RLS 和以 `tenant_id` 打头的索引。`llm_usage` 上按 trace 查的索引，设计示例只建了 `trace_id`，草稿改成 `(tenant_id, trace_id)`，与 §2.1 一致。

## 草稿里故意没建的对象

- `biz.task`、`biz.task_transition`、`biz.task_due_change`、`biz.outbox_event`。底座迁移来建。`biz.task_dependency` 也等架构师以后加，这次不建。
- `obs.v_draft_outcome`。它依赖 `ai.draft`，那张表还没落地。
- `obs.ai_risk_alert`、`obs.eval_run`。这次的范围是状态事件、日/周汇总、调用观测、峰谷和日历。
- 价格和峰谷时段的初始数据。可观测性设计写明不写死价格和时段。超管按官方价格页录入。第 1 周的工作日历也由超管手填，脚本不插入日期。

分区预建了 2026-11 到 2027-02。之后由作业按月提前建，不依赖 `pg_partman`。若架构师要用 `pg_partman`，移入时再换，表结构保持不变。

## 和设计文档的主要差别

周汇总是按日表里可以相加的列补的，设计正文只有日表。中位数、P85、返工率不在周表里，仍从明细算。

`llm_usage` 没有 `mode` 列，也没有 Key 指纹。`repair_retries` 限制在 0 到 1。线上评审表 `obs.online_eval_score` 只有分数和固定原因码，效能报告和查数写不进去。

已定口径：待验收码 `PENDING_ACCEPT`；没有「已完成 → 已关闭」；改期原因五个码见状态机文档；审计可以记 Key 末 4 位，观测表只用 `credential_id`。

仍待确认的降级码、`FTS_ONLY` 和 A17 按行还是按 trace，写在 `tracing-conventions.md` 文末。PR #6 的网关没有写出 `PRIMARY_ERROR`、`PRIMARY_TIMEOUT`、`LATENCY`、`FTS_ONLY`，所以 CHECK 先不加。
