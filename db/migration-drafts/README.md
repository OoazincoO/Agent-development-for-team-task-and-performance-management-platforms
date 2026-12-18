# 度量库迁移

度量迁移已经从本目录移到 Flyway 目录，版本改为 V202–V205。Flyway 不扫描本目录。本目录只留角色脚本和这份说明。

实际目录是 `backend/app/src/main/resources/db/migration/`。早期草稿写的 `backend/src/main/resources/db/migration` 是错的，架构师已确认用实际目录。

依据是 `docs/observability/效能度量与可观测性设计.md`。状态机说明在 `docs/observability/task-state-machine.md`，埋点约定在 `docs/observability/tracing-conventions.md`。

## 现在在哪里

| 原草稿 | 现在的文件 | 内容 |
|---|---|---|
| `roles.sql`（仍在本目录） | 不进 Flyway | 可选。缺失时创建 `obs_owner`、`tpm_app`、`obs_etl`，NOLOGIN、NOBYPASSRLS，不设口令。不创建 `obs_ops` |
| `V100__task_state_events.sql` | `V202__task_state_events.sql` | `obs.biz_event`，按月分区，租户 RLS。角色由本文件幂等创建 |
| `V101__metrics_aggregates.sql` | `V203__metrics_aggregates.sql` | 租户工作日历、个人/部门的日汇总和周汇总、AI 日/周汇总、任务累计成本、跨租户费用 |
| `V102__llm_observability.sql` | `V204__llm_observability.sql` | `llm_usage`、`ai_trace`、`ai_span`、线上评审分数、用户反馈 |
| `V103__price_band_and_calendar.sql` | `V205__price_band_and_calendar.sql` | 价目、`obs.price_band_rule`、`obs.cn_workday_calendar`、配额，并把 `obs` 下表、指定视图和函数的属主改成 `obs_owner` |

V202–V205 在移入时没有被占用，所以没有再往后顺延。

## 为什么不保留 V100–V103

架构师原先倾向保留 V100–V103。这里改号，是因为执行顺序，不是因为号被占了：

1. `V200__audit_append_only_hash_chain.sql` 和 `V201__audit_append_grant_ai_rw.sql` 已经在 `main` 上。安全同学要求不要改这两份文件，否则校验和对不上。
2. `obs_ops` 由 V200 无条件 `CREATE ROLE`。V202 只检查它是否存在，不存在就报错，不再创建。
3. Flyway 和 `security-db-tests` 都按版本号排序执行。若仍用 V100–V103，度量迁移会跑在 V200 之前，V100 里的 `obs_ops` 检查会失败。
4. 所以改成 V202–V205，排在 V201 之后。已合入 main 的迁移不改，包括网关 `V1__llmgw_credential_and_usage.sql`（`repair_kind` 仍是 `VARCHAR(12)`）。
5. V204 拥有 `obs.llm_usage` 的最终结构。表不存在时按分区表创建，`repair_kind` 为 `VARCHAR(16)`。若已有网关那张非分区表，先改名为 `obs.llm_usage_legacy`，避开 `idx_lu_trace`、`idx_lu_cfg` 和主键名，再建分区表并拷贝。拷贝时 `logical_model` 做 `upper()`，`call_mode` 原样保留。已经是分区表则不重建。`BUSINESS_RULE` 写入最终表。
6. `chk_llm_usage_call_mode` 允许 `LIVE`、`RECORD`、`REPLAY`、`MOCK`。`logical_model` 仍只有大写的 `CHAT`、`REASONER`、`EMBEDDING`、`RULE_TEMPLATE`。
7. `obs.v_llm_real_model_call.real_model_ok` 仅在 `call_mode IN ('LIVE','RECORD')` 且 `degrade_reason IS NULL` 且 `status = 'OK'` 时为真。MOCK 与 REPLAY 一样不算真实模型成功。日/周汇总、任务累计成本和 `ops_cost_daily` 的费用也只统计 `LIVE` 与 `RECORD`。

请架构师确认这个改号。

## 角色

`obs_owner`、`tpm_app`、`obs_etl` 由 V202 在不存在时创建，属性是 `NOLOGIN NOBYPASSRLS`，不设口令。已经存在则跳过，不改已有属性。

`obs_ops` 只由 V200 创建。V202 发现它不存在时会报错：`缺少角色 obs_ops。该角色由 V200__audit_append_only_hash_chain.sql 创建，请先执行该迁移`。

`roles.sql` 留在本目录，不进 Flyway，也不设口令。它不再创建 `obs_ops`：V200 的 `CREATE ROLE obs_ops` 没有 `IF NOT EXISTS`，脚本若先建出同名角色，V200 会失败。可以先执行 `roles.sql` 再跑迁移，也可以不执行，两种都能通过。登录账号不要写进仓库。需要看费用的人再 `GRANT obs_ops`。

V200 在顶层创建角色，V202 用和 V201 一样的 `DO` 块在角色不存在时创建。PostgreSQL 16 上这些语句可以放在 Flyway 的事务里，并随事务回滚。

## 执行顺序

在已经有底座 V1（`origin/feat/backend-foundation` 的 `V1__tenant_org_user.sql`）以及 `app_rw`、`app_owner`、`auth_definer` 的库上：

```text
psql -d <库名> -f backend/app/src/main/resources/db/migration/V200__audit_append_only_hash_chain.sql
psql -d <库名> -f backend/app/src/main/resources/db/migration/V201__audit_append_grant_ai_rw.sql
psql -d <库名> -f backend/app/src/main/resources/db/migration/V202__task_state_events.sql
psql -d <库名> -f backend/app/src/main/resources/db/migration/V203__metrics_aggregates.sql
psql -d <库名> -f backend/app/src/main/resources/db/migration/V204__llm_observability.sql
psql -d <库名> -f backend/app/src/main/resources/db/migration/V205__price_band_and_calendar.sql
```

可选地在上述文件之前执行 `psql -d <库名> -f db/migration-drafts/roles.sql`（文件里有 `\gexec`，需要 psql）。

应用连接使用 `tpm_app`，不要用超级用户。每个事务开始时执行：

```sql
SET LOCAL app.tenant_id = '<租户ID>';
```

RLS 策略是 `tenant_id = current_setting('app.tenant_id')::bigint`，没有 `missing_ok`，并且 `FORCE ROW LEVEL SECURITY`。新连接如果从没设过 `app.tenant_id`，查询会因参数不存在而失败。设过再 `RESET` 之后，当前会话里这个参数会变成空字符串，转换 `bigint` 同样失败，但 SQLSTATE 不是 42704。安全告警盯的是 42704。连接池请在归还连接时清掉租户，或者每次取出都重新 `SET LOCAL`。

## 哪些表没有 tenant_id

设计把下面几张定为平台级，迁移按设计不开租户 RLS：

| 表 | 原因 |
|---|---|
| `obs.cn_workday_calendar` | 全国工作日历，峰谷计价用 |
| `obs.price_band_rule` | 峰谷时段，平台一套 |
| `obs.model_price` | 价目，按模型和生效时间，不按租户 |

`obs.ops_cost_daily` 有 `tenant_id`，但是跨租户费用，没有 `dept_id`、`user_id`、`feature`。不开 RLS，只靠授权：`obs_etl` 可写，`obs_ops` 可读，`tpm_app` 没有权限。安全静态检查只对这张表、且仅在没有这三列时免去 RLS 要求。

其余业务表都有 `tenant_id`、RLS 和以 `tenant_id` 打头的索引。`llm_usage` 上按 trace 查的索引，设计示例只建了 `trace_id`，迁移改成 `(tenant_id, trace_id)`，与 §2.1 一致。

## 迁移里故意没建的对象

- `biz.task`、`biz.task_transition`、`biz.task_due_change`、`biz.outbox_event`。底座迁移来建。`biz.task_dependency` 也等架构师以后加，这次不建。
- `obs.v_draft_outcome`。它依赖 `ai.draft`，那张表还没落地。
- `obs.ai_risk_alert`、`obs.eval_run`。这次的范围是状态事件、日/周汇总、调用观测、峰谷和日历。
- 价格和峰谷时段的初始数据。可观测性设计写明不写死价格和时段。超管按官方价格页录入。第 1 周的工作日历也由超管手填，脚本不插入日期。

分区预建了 2026-11 到 2027-02。之后由作业按月提前建，不依赖 `pg_partman`。若架构师要用 `pg_partman`，再换，表结构保持不变。

## 和设计文档的主要差别

周汇总是按日表里可以相加的列补的，设计正文只有日表。中位数、P85、返工率不在周表里，仍从明细算。

`llm_usage` 没有 `mode` 列，也没有 Key 指纹。`repair_retries` 限制在 0 到 1。线上评审表 `obs.online_eval_score` 只有分数和固定原因码，效能报告和查数写不进去。

已定口径：待验收码 `PENDING_ACCEPT`；没有「已完成 → 已关闭」；改期原因五个码见状态机文档；审计可以记 Key 末 4 位，观测表只用 `credential_id`。

仍待确认的降级码、`FTS_ONLY` 和 A17 按行还是按 trace，写在 `tracing-conventions.md` 文末。PR #6 的网关没有写出 `PRIMARY_ERROR`、`PRIMARY_TIMEOUT`、`LATENCY`、`FTS_ONLY`，所以 CHECK 先不加。
