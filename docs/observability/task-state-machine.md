# 任务状态机（度量草案）

这份说明给业务服务和统计作业对齐用。状态和谁可以点按钮，以 PRD 3.2.2、技术设计文档 6.1 为准。指标怎么从这些迁移取数，以《效能度量与可观测性设计》第 1 章和第 2.3 节为准。本文不改那份设计的正文。

业务表由架构师在底座迁移里建，目录是 `backend/src/main/resources/db/migration`，版本 V1 到 V99。这里只约定每次合法迁移要写出什么事件，统计服务再把它落进 `obs.biz_event`。事件表见 `db/migration-drafts/V100__task_state_events.sql`。

已定（架构师，以技术设计为准）：待验收码只用 `PENDING_ACCEPT`。统计 SQL 不再使用 `IN_REVIEW`。`DONE` 是成功终态，没有「已完成 → 已关闭」。`CLOSED` 只能从待开始、进行中、待验收进入，并且必须带 `close_reason`。判断一张任务是否曾经完成，用 `completed_at`，不靠关到 `CLOSED`。

## 1. 状态

主状态五段：待开始、进行中、待验收、已完成、已关闭。

| 中文 | 状态码 | 说明 |
|---|---|---|
| 待开始 | `TODO` | 创建后的初始状态 |
| 进行中 | `IN_PROGRESS` | 负责人已开始 |
| 待验收 | `PENDING_ACCEPT` | 唯一用这个码。不用 `IN_REVIEW` |
| 已完成 | `DONE` | 验收通过后的成功终态。仍可重新打开回到进行中 |
| 已关闭 | `CLOSED` | 只从未完成状态进入。必须带 `close_reason` |

完成类指标过滤旧数据和当前数据都用 `completed_at IS NOT NULL`。重新打开会清空 `completed_at`。

阻塞不是状态。PRD 3.2.2 和技术设计 6.1 都把它定义成任务上的标记：`blocked` 加上阻塞原因。设置或取消阻塞不改变主状态。

关闭原因只有这五个码：`CANCELLED`（需求取消）、`DUPLICATE`（重复）、`INVALID`（无效）、`MERGED`（合并）、`ABANDONED`（放弃）。前四个是作废，完成率和延期率的分母剔除。`ABANDONED` 留在分母里，算未完成，也算延期。

## 2. 状态图

```mermaid
stateDiagram-v2
  [*] --> 待开始: 创建
  待开始 --> 进行中: 负责人开始
  进行中 --> 待验收: 负责人提交验收
  待验收 --> 已完成: 验收通过
  待验收 --> 进行中: 驳回
  已完成 --> 进行中: 重新打开
  待开始 --> 已关闭: 关闭
  进行中 --> 已关闭: 关闭
  待验收 --> 已关闭: 关闭
```

`DONE` 没有指向 `CLOSED` 的线。已完成的任务要看 `completed_at`。从已完成直接关闭是非法迁移。

非法迁移直接拒绝，事务回滚，不写历史，也不写出事件。包括：已完成再到已关闭、跳过待验收直接完成、从已关闭再打开、负责人验收自己的任务、驳回或关闭时不填原因、父任务还有未完成的子任务就提交验收。乐观锁冲突同样回滚。非法迁移和版本冲突按技术设计返回 409。员工验收自己的任务返回 403。

看板拖拽和按钮走同一个入口：`TaskStateMachine.transit`。写接口带 `Idempotency-Key`，Redis 记 24 小时。

## 3. 谁可以触发

AI 不直接改状态。用户确认草稿之后，AI 服务用写权限的委托令牌调用业务正式接口，操作人仍是发起用户，`acting_agent` 记 `ai-assistant`。当前产品路径里，这条链路用于创建子任务，子任务的初始状态是待开始。开始、提交验收、验收、驳回、重新打开、关闭，都由人操作。

没有定时任务会自动改状态。子任务都完成了，父任务也不会自己进入待验收，仍要负责人提交。逾期和在制品由统计作业读当前状态计算，每 5 分钟刷新 Gauge，不改任务。

| 迁移 | 动作 | 触发者 | 约束 | 同一事务里回填的任务字段 |
|---|---|---|---|---|
| 创建 → 待开始 | 创建 | 人；或用户确认草稿后由 AI 代调正式接口 | 负责人、截止日必填 | `created_at`、`is_leaf`、`source`、`is_backfill` |
| 待开始 → 进行中 | `start` | 负责人 | — | 若是第一次：`first_in_progress_at`，并把当时的 `due_date` 写入 `baseline_due_date` |
| 进行中 → 待验收 | `submit` | 负责人 | 有子任务时，子任务都已完成或已关闭 | `last_submitted_at` = 这次进入待验收的时间 |
| 待验收 → 已完成 | `accept` | 创建人或部门主管 | 负责人不能验收自己的任务；创建人就是负责人时由主管验收 | `accepted_submitted_at` = 这次被通过的 `last_submitted_at`，并写 `completed_at` |
| 待验收 → 进行中 | `reject` | 创建人或部门主管 | 驳回原因必填 | 不改 `completed_at` |
| 已完成 → 进行中 | `reopen` | 创建人或部门主管 | 原因必填 | 清空 `completed_at` 和 `accepted_submitted_at`，`rework_count` 加 1。`first_in_progress_at` 保留第一次的值 |
| 待开始 / 进行中 / 待验收 → 已关闭 | `close` | 部门主管或超管 | `close_reason` 必填。不能从已完成关闭 | `closed_at`。`completed_at` 仍为空 |
| 设置或取消阻塞 | 不叫状态迁移 | 负责人或主管 | 阻塞原因必填。依赖任务以后记在 `biz.task_dependency` | 只改 `blocked`。主状态不动。事件名 `task.blocked_changed` |

截止日变更也不是状态迁移。负责人申请，主管审批；主管自己改，直接生效并留痕。只有 `reason_type = REQUIREMENT_CHANGE` 且主管审批通过，才重置 `baseline_due_date`。员工申请的延后只改 `due_date`。

## 4. 每次迁移要写的事件

业务服务在同一个事务里写三样东西：任务当前状态、状态历史、Outbox。事务提交之后，Relay 把 Outbox 投到 RabbitMQ。统计服务消费后写入 `obs.biz_event`。三样有一件失败就全部回滚。

历史表用 `biz.task_transition`，改期表用 `biz.task_due_change`。两张表都由架构师在底座迁移里建，本草案不重建。度量读取时，迁移行要有变更当时的 `assignee_id`、`dept_id` 快照；关闭行要有 `close_reason`。改期行要有 `resets_baseline`。驳回、重新打开、关闭的原因长文本留在 `biz.task_transition`，不进事件 `props`。

统计 SQL 引用示例（待验收提交时间，以及“是否完成”）：

```sql
SELECT MAX(h.changed_at) AS last_submit_at
FROM biz.task_transition h
WHERE h.tenant_id = :tenant
  AND h.task_id = :task
  AND h.to_status = 'PENDING_ACCEPT';

-- 完成看 completed_at。DONE 不会再关到 CLOSED。
-- WHERE t.completed_at IS NOT NULL
--   AND t.is_leaf = true
```

### 4.1 Outbox 行

按可观测性设计 §2.3：

| 字段 | 要求 |
|---|---|
| `id` | 雪花 ID，也是后面 `obs.biz_event.event_id` |
| `tenant_id` | 必填 |
| `aggregate_type` | 任务用 `task`，日报用 `daily_report` |
| `aggregate_id` | 任务 ID 或日报 ID |
| `event_type` | 见下表 |
| `event_version` | 现在固定 1 |
| `payload` | 只放 ID、状态码、时间、枚举。不放标题、描述、评论、日报正文、阻塞原因长文本、提示词、Key |
| `traceparent` | 当前链路的 W3C `traceparent`，没有则空 |
| `created_at` | 写入时间 |

交换机用 `biz.events`（topic）。不使用 `tpm.events`。路由键用事件名，例如 `task.status_changed`。消费失败 3 次进 `metrics.events.dlq`。

### 4.2 `obs.biz_event` 行

| 字段 | 要求 |
|---|---|
| `event_id` | 等于 Outbox 的 `id`；前端埋点用雪花 ID |
| `tenant_id` | 必填 |
| `event_type` | 与 Outbox 相同 |
| `source` | `OUTBOX`、`FRONTEND` 或 `JOB` |
| `occurred_at` | 业务发生时间，`timestamptz` |
| `user_id`、`dept_id` | 事件发生时的人和部门快照。系统任务可以没有 `user_id` |
| `task_id` 或 `report_id` | 对应聚合 |
| `trace_id`、`ai_trace_id` | 32 位小写十六进制，没有则空 |
| `props` | 下面各事件的字段。默认 `{}` |

重复消息用：

```sql
INSERT INTO obs.biz_event (...)
VALUES (...)
ON CONFLICT (tenant_id, event_id, occurred_at) DO NOTHING;
```

统计时区一律 `Asia/Shanghai`。

### 4.3 各事件的 `props`

创建只发 `task.created`，不再另发一条 `from_status` 为空的 `task.status_changed`，避免创建被算成一次状态流转。若架构师两件都发，统计只把 `task.created` 当作进入待开始。

| 事件 | `props` 里要有的字段 |
|---|---|
| `task.created` | `to_status`、`creator_id`、`assignee_id`、`dept_id`、`parent_id`、`is_leaf`、`priority`、`due_date`、`is_backfill`、`source`、`ai_draft_id` |
| `task.status_changed` | `action`、`from_status`、`to_status`、`operator_id`、`acting_agent`、`ai_draft_id`、`assignee_id`、`dept_id`、`is_leaf`。第一次进入进行中再带 `first_in_progress_at`、`baseline_due_date`。每次进入待验收带 `last_submitted_at`。验收通过带 `accepted_submitted_at`、`completed_at`。重新打开带 `rework_count`，并带上“`completed_at` 与 `accepted_submitted_at` 已清空”。关闭带 `close_reason`、`closed_at` |
| `task.deadline_changed` | `old_due_date`、`new_due_date`、`reason_type`、`changed_by`、`approved_by`、`resets_baseline` |
| `task.blocked_changed` | `blocked`、`operator_id`、`assignee_id`、`dept_id`。事件名已定。依赖任务以后由架构师加 `biz.task_dependency`，这次不放依赖正文 |
| `task.subtask.created_manually` | 手工补做子任务时使用，给人工介入率对照。带 `parent_id`、`source=MANUAL` |
| `report.submitted` | `report_date`、`submitted_at`、`source`、`hours_total`。不放日报正文 |
| `report.reviewed` | `reviewed_at`、`reviewer_id` |

`reason_type` 只用这五个码：`REQUIREMENT_CHANGE`、`DELAY`、`DEPENDENCY_BLOCKED`、`UNDERESTIMATED`、`OTHER`。只有 `REQUIREMENT_CHANGE` 且主管审批通过才把 `resets_baseline` 写成 true。`DELAY` 是员工申请的延后，只改 `due_date`。

前端埋点（`ui.ai_result_rendered`、`ui.simplified_mode_shown` 等）也进这张表，`source = FRONTEND`，同样不放提示词和绩效数字。

日终用业务表对一遍增量。差异大于 0.5% 告警。事件只是增量来源，看板读的是同一套汇总表。

## 5. 十项业务指标依赖哪些事件

十项是设计文档 §1.2 的 B1 到 B10。阻塞时长不单列成指标。

共同规则：

- 软删除（`deleted = true`）全部剔除。
- 作废关闭不进完成率、延期率的分母。`ABANDONED` 进分母。
- 到期类指标和 B2 按时完成率都只统计叶子任务（`is_leaf = true`）。无截止日的任务不进这些指标。
- 考核口径用 `baseline_due_date`，运营口径用 `due_date`。两套都算。
- 完成类按 `completed_at` 归到周期，到期类按截止日归到周期。周是周一 00:00 到周日 24:00，月是自然月。
- 人的归属取事件发生时的 `assignee_id`、`dept_id`，调岗不改历史。
- 比率在人数或任务数小于 5 时不返回百分比。本文不重复各指标的目标值，目标值以设计文档的建议初始值为准。

工作时长和请假的扣法见第 7 节。周转、停留不扣个人请假。请假只影响饱和度和日报应提交人日。

### B1 任务完成率

依赖 `task.created`、`task.status_changed`、`task.deadline_changed`。分母还要能看出叶子、补录、作废。

- 起点：没有单独的“开始计时”。分母是截止日落在周期内的有效叶子任务。
- 终点：`completed_at` 有值，并且不晚于统计时点。已完成不会再关到已关闭。作废关闭没有 `completed_at`，不进分子。
- 重新打开会清空 `completed_at`，以最后一次验收通过为准，并计一次返工。
- 补录（`is_backfill`）不进这指标。考核 / 运营两套截止日各算一次。

### B2 按时完成率

依赖进入待验收和验收通过这两次 `task.status_changed`，以及 `task.deadline_changed`。

- 任务归到哪个周期，看 `completed_at`。
- 算不算按时，只看 `accepted_submitted_at` 是否不晚于截止日 23:59:59.999。不用 `completed_at` 比截止日，主管验收慢不算员工延期。
- 起点是“最终验收通过的那次提交待验收”，也就是 `PENDING_ACCEPT → DONE` 时复制过去的 `last_submitted_at`。
- 重新打开后再次验收，用新的 `accepted_submitted_at`，并计一次返工。
- `is_backfill = true` 不进这指标。
- 和到期类一样，只计叶子任务。父任务不进分子和分母。

### B3 延期率，以及 B3a 当前逾期在途数

依赖和 B1 相同，另外用状态历史判断当前这次待验收是什么时候提交的。

延期的三种情况：

1. 已完成，但 `accepted_submitted_at` 晚于截止日。
2. 统计时点还没完成，并且不是“待验收待定”。
3. `close_reason = ABANDONED`。

待验收待定：统计时点还停在待验收，而且这次提交时间不晚于截止日。先不记延期。周、月汇总滚动重算最近 4 周，验收之后落定。

- 归属周期看截止日，不是看完成时间。截止日在 3 月、4 月才完成，记在 3 月。
- 只有需求变更且主管审批通过才重置基线。
- B3a 不是事件累加。它是当前状态还在待开始、进行中或待验收，并且 `due_date` 早于今天的任务数。每 5 分钟刷新。部门 Gauge 可以用 `tenant`、`dept` 标签，不用 `user_id`。

### B4 周转时长，B4a 开发周期，B4b 各状态停留

依赖 `task.created` 和全部 `task.status_changed`。未完成的任务不进 B4、B4a，只进“在途老化”（当前状态已经停了多久）。已关闭且从未完成的，不计周转。

| 指标 | 起点 | 终点 | 归到哪个周期 |
|---|---|---|---|
| B4 周转（Lead Time） | `created_at` | `completed_at` | 完成所在的周或月，整段不拆开 |
| B4a 开发周期（Cycle Time） | `first_in_progress_at`（第一次进入进行中，重新打开不改这个时间） | `completed_at` | 同上 |
| B4b 停留 | 每次进入该状态的 `changed_at` | 下一次状态变更的 `changed_at`。同一状态的多段加在一起 | 按天切开，写进当天的 `dwell_hours` |

分布用中位数和 P85，不用平均数。日表里的 `lead_time_hours_sum` 只是小时合计，不能拿来当周转时长。周表同样只加合计，中位数按完成周期从明细算。

状态历史缺失的存量数据，用 `created_at` 和 `completed_at` 兜底，并标 `data_quality = PARTIAL`。这个标记只用于历史缺失，不用于日历缺天。

### B5 工作饱和度

不依赖任务状态迁移。依赖 `report.submitted` 里的 `hours_total`、`obs.work_calendar`，以及请假工时。

- 分子：周期内日报条目的小时合计。非工作日的加班记在分子里，不记进分母。单日登记大于 16 小时的，按 16 小时截断，并标数据质量问题。
- 分母：应出勤工作日数 × 当天 `work_hours`（默认 8）− 请假工时。应出勤按 `joined_at` 到 `left_at` 的在职区间算。
- 未交日报的日子：分子不加，分母照加。提交率低于 80% 时，饱和度显示“不可信”。
- 部门值用成员饱和度的中位数。
- MVP 没有请假模块时，请假工时取 0，报告里写明。

### B6 日报提交率、及时率、点评率

依赖 `report.submitted`、`report.reviewed` 和 `obs.work_calendar`。

- 应提交：每个应出勤的人日。整天请假的人日不计入。草稿不算提交。同一天多次提交只算一次。超管和部门主管默认不在应提交名单里，可以配置。
- 提交率的分子：状态为已提交的人日。AI 草稿由员工本人提交的，算提交，`source = AI_DRAFT`。
- 及时：`submitted_at` 不晚于 `report_date` 次日 10:00（Asia/Shanghai）。日指标在次日 10:05 计算。
- 点评率：`reviewed_at` 有值的日报 / 已提交日报。按周。
- 技术设计里的日报状态还有 `RETURNED`。退回之后如果没有再次提交，不计入已提交。这一点需要产品确认。

### B7 验收驳回率，B7a 返工率

依赖 `task.status_changed`。

- 驳回率按次数，归到变更所在的周期。分子是待验收 → 进行中。分母是进入待验收的次数。
- 验收人与当时负责人是同一人时，设计要求这次不进驳回率分母，并在治理看板上提示。接口本身又禁止自验收。正常数据里这类次数应为 0。事件里同时有 `operator_id` 和 `assignee_id`，统计可以比对。
- 返工率按任务，归到完成所在的周期。分子是已完成任务里，至少有一次驳回，或者有一次已完成 → 进行中。分母是已完成任务。作废任务剔除。
- 返工率不能把每天的驳回次数相加后再除，一条任务会被算重。周表只存 `review_enter_cnt` 和 `review_reject_cnt`，供驳回率使用。返工率读事件或历史。

### B8 吞吐量

依赖验收通过那次 `task.status_changed`（写出 `completed_at`）。周期内 `completed_at` 落在周期里的有效任务数。加权：P0 = 3，P1 = 2，P2 = 1，这三项是设计文档里的；P3 = 1，是这次定的。设计文档没有写出的其他优先级不加权，等产品补，不自行赋值。只做同一团队前后对比。

### B9 在制品 WIP

当前状态为进行中的任务数 / 部门在岗人数。每 5 分钟刷新，不从历史事件相加。周表的 `wip_eow` 取周日日终值，禁止把 7 天的 WIP 加总。

### B10 截止日变更率

依赖 `task.deadline_changed`。分子是周期内发生过截止日后移的有效任务。分母是周期内到期的有效叶子任务。截止日提前的不计。`reason_type = REQUIREMENT_CHANGE` 且 `resets_baseline = true` 的单列，不和普通后移混成一个数。

## 6. 阻塞

阻塞时长不单列指标。设置或取消阻塞写 `task.blocked_changed`，`props` 里有 `blocked` 和当时的负责人、部门。阻塞原因长文本留在业务表。依赖任务以后由架构师在任务模块加 `biz.task_dependency`，本草案不建这张表，事件里也不放依赖正文。风险规则里的“阻塞超过 2 个工作日”仍是预警候选，不是 B1 到 B10。

## 7. 工作日历和请假

两张日历：

| 表 | 谁用 | 有没有 `tenant_id` |
|---|---|---|
| `obs.work_calendar` | 饱和度、周转和停留的工作时长、日报应出勤 | 有，按租户 RLS |
| `obs.cn_workday_calendar` | DeepSeek 峰谷计价，判断工作日还是休息日 | 没有。平台级 |

不能用“周一到周五”代替日历。

第 1 周（PRD 第 7 章：2026-12-01 至 2026-12-07）由超管在后台逐日维护 `obs.work_calendar`：这一天是不是工作日、当天标准工时是多少。迁移脚本不预置任何日期。PRD 第 8 章仍把“工作日历和请假由谁维护”列为待确认，建议是超管后台手动维护。本草案按第 1 周先由超管手填来写。

租户日历可以先从全国日历复制，再改本公司的安排。改租户日历不影响计价。全国日历缺某一天时，峰谷规则匹配不到，计价按设计落到 `PEAK`，并打点 `llmgw_price_band_unmatched_total`。

自然时长 = 终点 − 起点，单位小时。日历里没有这一天时，这一天不计入工作时长。`data_quality = PARTIAL` 只用于状态历史缺失，不用于日历缺天。

请假：

- B5 分母减去 `leave_record.hours`。MVP 没有请假模块，这项取 0，报告里注明。
- B6：整天请假的人日不计入应提交。
- B4、B4a、B4b 不扣个人请假。设计没有写这项扣除。阻塞时长不单列，也就没有单独的请假扣除。

工作时长已定，B4、B4a、B4b 用同一套：

- 只在 `is_workday = true` 的日期上计算，时区 `Asia/Shanghai`。
- 切段窗口是当天 09:00–18:00。
- 日工时是 `work_calendar.work_hours`，默认 8。窗口盖满 09:00–18:00 的那一天记 8 小时。
- 只盖住窗口的一部分时，按这段时钟时间占整个窗口的比例乘以 8 小时。
- 午休不再另扣。不在 09:00–18:00 里面再挖掉一小时。
- B5 的分母仍是应出勤工作日数 × 当天 `work_hours`（默认 8）− 请假工时。

## 8. 已定和仍待确认

已定：

1. 待验收只用 `PENDING_ACCEPT`。统计 SQL 不用 `IN_REVIEW`。
2. 没有「已完成 → 已关闭」。`DONE` 是成功终态。`CLOSED` 只能从未完成状态进入，必须带 `close_reason`。是否完成用 `completed_at`。
3. 历史表 `biz.task_transition`，改期表 `biz.task_due_change`。迁移行带 `assignee_id`、`dept_id`，关闭带 `close_reason`，改期带 `resets_baseline`。底座迁移来建，本草案只引用。
4. 改期原因：`REQUIREMENT_CHANGE`、`DELAY`、`DEPENDENCY_BLOCKED`、`UNDERESTIMATED`、`OTHER`。
5. 交换机 `biz.events`。
6. 阻塞事件 `task.blocked_changed`。依赖表以后是 `biz.task_dependency`。阻塞时长不单列指标。
7. B2 只计叶子任务。B4 按 09:00–18:00，日工时 8 小时，午休不再扣。吞吐量 P3 = 1；P0 = 3、P1 = 2、P2 = 1 仍是设计文档里的数。
8. 底座目录 `backend/src/main/resources/db/migration`，V1–V99 留给底座。V100–V103 等底座 PR 合入后再移入。

仍待确认：

1. 创建时是否只发 `task.created`，不再另发一条进入待开始的 `task.status_changed`。本文仍按只发 `task.created` 写；若两件都发，统计只把 `task.created` 当作进入待开始。
2. 日报退回（`RETURNED`）之后没有再次提交，是否不算已提交。
3. 第 1 周之后，工作日历和请假是否仍由超管手动维护。PRD 第 8 章还开着。第 1 周已按超管手填。
4. 设计文档没有给出的其他优先级如何加权。P0 到 P3 已经有权重，不再新编。
