-- 指标日汇总、周汇总，以及任务累计 AI 成本和跨租户费用表。
-- 原草稿 V101__metrics_aggregates.sql，版本改为 V203。
-- 日表的列对齐《效能度量与可观测性设计》§2.7。
-- 周表是本草案按同一套可加计数增加的。中位数、P85、返工率不能由日计数相加得到，仍读明细。
-- 依据：设计文档 §1.1、§1.2、§2.7。

-- 租户工作日历。饱和度、工作时长用这张表，不能用“周一到周五”硬算。
-- 第 1 周（2026-12-01 至 2026-12-07）由超管在后台逐日维护，本文件不插入日期。
CREATE TABLE obs.work_calendar (
    tenant_id       BIGINT        NOT NULL,
    cal_date        date          NOT NULL,
    is_workday      BOOLEAN       NOT NULL,
    work_hours      NUMERIC(4,1)  NOT NULL DEFAULT 8,
    note            VARCHAR(64),
    PRIMARY KEY (tenant_id, cal_date),
    CONSTRAINT chk_work_calendar_hours CHECK (work_hours > 0 AND work_hours <= 24)
);

COMMENT ON TABLE obs.work_calendar IS
    '租户工作日历。第 1 周由超管手动维护。可从 obs.cn_workday_calendar 复制后再改本公司安排，本公司调整不影响峰谷计价。';
COMMENT ON COLUMN obs.work_calendar.work_hours IS
    '当日标准工时，默认 8。B4 工作时长按 09:00–18:00 切段，满窗记 8 小时，午休不再另扣。B5 分母用这个数。';
COMMENT ON COLUMN obs.work_calendar.note IS '短备注，例如调休。不放个人请假原因。';

SELECT obs.apply_tenant_rls('obs.work_calendar');

-- 个人日汇总。敏感：仅本人与直属主管可读，超管需有效查看申请。RLS 只隔离租户，人级权限在应用层。
CREATE TABLE obs.metric_daily_user (
    tenant_id           BIGINT        NOT NULL,
    stat_date           date          NOT NULL,
    user_id             BIGINT        NOT NULL,
    dept_id             BIGINT        NOT NULL,
    due_valid_cnt       INT           NOT NULL DEFAULT 0,
    due_done_cnt        INT           NOT NULL DEFAULT 0,
    due_ontime_cnt      INT           NOT NULL DEFAULT 0,
    due_valid_cnt_cur   INT           NOT NULL DEFAULT 0,
    due_ontime_cnt_cur  INT           NOT NULL DEFAULT 0,
    done_cnt            INT           NOT NULL DEFAULT 0,
    done_ontime_cnt     INT           NOT NULL DEFAULT 0,
    review_enter_cnt    INT           NOT NULL DEFAULT 0,
    review_reject_cnt   INT           NOT NULL DEFAULT 0,
    lead_time_hours_sum NUMERIC(12,2) NOT NULL DEFAULT 0,
    wip_eod             INT           NOT NULL DEFAULT 0,
    overdue_open_eod    INT           NOT NULL DEFAULT 0,
    report_required     SMALLINT      NOT NULL DEFAULT 0,
    report_submitted    SMALLINT      NOT NULL DEFAULT 0,
    report_ontime       SMALLINT      NOT NULL DEFAULT 0,
    logged_hours        NUMERIC(6,2)  NOT NULL DEFAULT 0,
    available_hours     NUMERIC(6,2)  NOT NULL DEFAULT 0,
    ai_used             BOOLEAN       NOT NULL DEFAULT false,
    calc_version        VARCHAR(16)   NOT NULL,
    calculated_at       timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, stat_date, user_id),
    CONSTRAINT chk_mdu_nonneg CHECK (
        due_valid_cnt >= 0 AND due_done_cnt >= 0 AND due_ontime_cnt >= 0
        AND due_valid_cnt_cur >= 0 AND due_ontime_cnt_cur >= 0
        AND done_cnt >= 0 AND done_ontime_cnt >= 0
        AND review_enter_cnt >= 0 AND review_reject_cnt >= 0
        AND lead_time_hours_sum >= 0 AND wip_eod >= 0 AND overdue_open_eod >= 0
        AND report_required >= 0 AND report_submitted >= 0 AND report_ontime >= 0
        AND logged_hours >= 0 AND available_hours >= 0
    )
);

COMMENT ON TABLE obs.metric_daily_user IS
    '个人日汇总。比率在人数或任务数小于 5 时不在查询层输出百分比。超管看个人行必须先有 biz.perf_view_grant。';
COMMENT ON COLUMN obs.metric_daily_user.dept_id IS '当日所属部门快照。调岗不改写已经落下的日期。';
COMMENT ON COLUMN obs.metric_daily_user.due_valid_cnt IS '当日到期有效叶子任务数，考核口径用基线截止日。';
COMMENT ON COLUMN obs.metric_daily_user.due_valid_cnt_cur IS '当日到期有效叶子任务数，运营口径用当前截止日。';
COMMENT ON COLUMN obs.metric_daily_user.lead_time_hours_sum IS
    '当日完成任务的周转小时合计。中位数和 P85 不存在这列里，按完成周期从状态历史算。';
COMMENT ON COLUMN obs.metric_daily_user.calc_version IS '口径版本。口径变更后递增，历史行保留，可以重算。';

CREATE INDEX idx_mdu_dept ON obs.metric_daily_user (tenant_id, dept_id, stat_date);

-- 部门日汇总。
CREATE TABLE obs.metric_daily_dept (
    tenant_id              BIGINT        NOT NULL,
    stat_date              date          NOT NULL,
    dept_id                BIGINT        NOT NULL,
    headcount              INT           NOT NULL,
    due_valid_cnt          INT           NOT NULL DEFAULT 0,
    due_done_cnt           INT           NOT NULL DEFAULT 0,
    due_ontime_cnt         INT           NOT NULL DEFAULT 0,
    done_cnt               INT           NOT NULL DEFAULT 0,
    done_ontime_cnt        INT           NOT NULL DEFAULT 0,
    review_enter_cnt       INT           NOT NULL DEFAULT 0,
    review_reject_cnt      INT           NOT NULL DEFAULT 0,
    deadline_postponed_cnt INT           NOT NULL DEFAULT 0,
    dwell_hours            JSONB         NOT NULL DEFAULT '{}'::jsonb,
    wip_eod                INT           NOT NULL DEFAULT 0,
    overdue_open_eod       INT           NOT NULL DEFAULT 0,
    report_required        INT           NOT NULL DEFAULT 0,
    report_submitted       INT           NOT NULL DEFAULT 0,
    report_reviewed        INT           NOT NULL DEFAULT 0,
    logged_hours           NUMERIC(10,2) NOT NULL DEFAULT 0,
    available_hours        NUMERIC(10,2) NOT NULL DEFAULT 0,
    calc_version           VARCHAR(16)   NOT NULL,
    calculated_at          timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, stat_date, dept_id),
    CONSTRAINT chk_mdd_nonneg CHECK (
        headcount >= 0 AND due_valid_cnt >= 0 AND due_done_cnt >= 0 AND due_ontime_cnt >= 0
        AND done_cnt >= 0 AND done_ontime_cnt >= 0
        AND review_enter_cnt >= 0 AND review_reject_cnt >= 0 AND deadline_postponed_cnt >= 0
        AND wip_eod >= 0 AND overdue_open_eod >= 0
        AND report_required >= 0 AND report_submitted >= 0 AND report_reviewed >= 0
        AND logged_hours >= 0 AND available_hours >= 0
    ),
    CONSTRAINT chk_mdd_dwell_object CHECK (jsonb_typeof(dwell_hours) = 'object')
);

COMMENT ON TABLE obs.metric_daily_dept IS
    '部门日汇总。跨部门人数小于 3 的部门在查询层并入“其他”，本表仍按真实部门存。';
COMMENT ON COLUMN obs.metric_daily_dept.dwell_hours IS
    '各状态当日工作小时。键只用 TODO、IN_PROGRESS、PENDING_ACCEPT、DONE、CLOSED。不用 IN_REVIEW。值是小时，不是百分比。';
COMMENT ON COLUMN obs.metric_daily_dept.headcount IS '当日在岗人数，不把多日人数相加。';

CREATE INDEX idx_mdd_dept ON obs.metric_daily_dept (tenant_id, dept_id, stat_date);

-- 个人周汇总。一周是周一 00:00 到周日 24:00（ISO 周，Asia/Shanghai）。
-- 同一个人周中调岗会有两行，按日汇总里的部门拆开。
CREATE TABLE obs.metric_weekly_user (
    tenant_id           BIGINT        NOT NULL,
    week_start          date          NOT NULL,
    user_id             BIGINT        NOT NULL,
    dept_id             BIGINT        NOT NULL,
    due_valid_cnt       INT           NOT NULL DEFAULT 0,
    due_done_cnt        INT           NOT NULL DEFAULT 0,
    due_ontime_cnt      INT           NOT NULL DEFAULT 0,
    due_valid_cnt_cur   INT           NOT NULL DEFAULT 0,
    due_ontime_cnt_cur  INT           NOT NULL DEFAULT 0,
    done_cnt            INT           NOT NULL DEFAULT 0,
    done_ontime_cnt     INT           NOT NULL DEFAULT 0,
    review_enter_cnt    INT           NOT NULL DEFAULT 0,
    review_reject_cnt   INT           NOT NULL DEFAULT 0,
    lead_time_hours_sum NUMERIC(12,2) NOT NULL DEFAULT 0,
    wip_eow             INT           NOT NULL DEFAULT 0,
    overdue_open_eow    INT           NOT NULL DEFAULT 0,
    report_required     SMALLINT      NOT NULL DEFAULT 0,
    report_submitted    SMALLINT      NOT NULL DEFAULT 0,
    report_ontime       SMALLINT      NOT NULL DEFAULT 0,
    logged_hours        NUMERIC(8,2)  NOT NULL DEFAULT 0,
    available_hours     NUMERIC(8,2)  NOT NULL DEFAULT 0,
    ai_used             BOOLEAN       NOT NULL DEFAULT false,
    calc_version        VARCHAR(16)   NOT NULL,
    calculated_at       timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, week_start, user_id, dept_id),
    CONSTRAINT chk_mwu_week_start CHECK (extract(isodow FROM week_start) = 1),
    CONSTRAINT chk_mwu_nonneg CHECK (
        due_valid_cnt >= 0 AND due_done_cnt >= 0 AND due_ontime_cnt >= 0
        AND due_valid_cnt_cur >= 0 AND due_ontime_cnt_cur >= 0
        AND done_cnt >= 0 AND done_ontime_cnt >= 0
        AND review_enter_cnt >= 0 AND review_reject_cnt >= 0
        AND lead_time_hours_sum >= 0 AND wip_eow >= 0 AND overdue_open_eow >= 0
        AND report_required >= 0 AND report_submitted >= 0 AND report_ontime >= 0
        AND logged_hours >= 0 AND available_hours >= 0
    )
);

COMMENT ON TABLE obs.metric_weekly_user IS
    '个人周汇总，由日汇总的可加列按周相加。wip_eow 和 overdue_open_eow 只取该部门这一周最后一天的日终值，禁止把 7 天的在制品相加。返工率和周转中位数不在这张表里。';
COMMENT ON COLUMN obs.metric_weekly_user.week_start IS '该 ISO 周的周一，Asia/Shanghai。';
COMMENT ON COLUMN obs.metric_weekly_user.wip_eow IS '周末（或该用户当周在这个部门的最后一天）的在制品，对应日表 wip_eod。';
COMMENT ON COLUMN obs.metric_weekly_user.ai_used IS '这一周在该部门任一天用过 AI 则为 true。';

CREATE INDEX idx_mwu_dept ON obs.metric_weekly_user (tenant_id, dept_id, week_start);

CREATE TABLE obs.metric_weekly_dept (
    tenant_id              BIGINT        NOT NULL,
    week_start             date          NOT NULL,
    dept_id                BIGINT        NOT NULL,
    headcount_eow          INT           NOT NULL,
    due_valid_cnt          INT           NOT NULL DEFAULT 0,
    due_done_cnt           INT           NOT NULL DEFAULT 0,
    due_ontime_cnt         INT           NOT NULL DEFAULT 0,
    done_cnt               INT           NOT NULL DEFAULT 0,
    done_ontime_cnt        INT           NOT NULL DEFAULT 0,
    review_enter_cnt       INT           NOT NULL DEFAULT 0,
    review_reject_cnt      INT           NOT NULL DEFAULT 0,
    deadline_postponed_cnt INT           NOT NULL DEFAULT 0,
    dwell_hours            JSONB         NOT NULL DEFAULT '{}'::jsonb,
    wip_eow                INT           NOT NULL DEFAULT 0,
    overdue_open_eow       INT           NOT NULL DEFAULT 0,
    report_required        INT           NOT NULL DEFAULT 0,
    report_submitted       INT           NOT NULL DEFAULT 0,
    report_reviewed        INT           NOT NULL DEFAULT 0,
    logged_hours           NUMERIC(10,2) NOT NULL DEFAULT 0,
    available_hours        NUMERIC(10,2) NOT NULL DEFAULT 0,
    calc_version           VARCHAR(16)   NOT NULL,
    calculated_at          timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, week_start, dept_id),
    CONSTRAINT chk_mwd_week_start CHECK (extract(isodow FROM week_start) = 1),
    CONSTRAINT chk_mwd_nonneg CHECK (
        headcount_eow >= 0 AND due_valid_cnt >= 0 AND due_done_cnt >= 0 AND due_ontime_cnt >= 0
        AND done_cnt >= 0 AND done_ontime_cnt >= 0
        AND review_enter_cnt >= 0 AND review_reject_cnt >= 0 AND deadline_postponed_cnt >= 0
        AND wip_eow >= 0 AND overdue_open_eow >= 0
        AND report_required >= 0 AND report_submitted >= 0 AND report_reviewed >= 0
        AND logged_hours >= 0 AND available_hours >= 0
    ),
    CONSTRAINT chk_mwd_dwell_object CHECK (jsonb_typeof(dwell_hours) = 'object')
);

COMMENT ON TABLE obs.metric_weekly_dept IS
    '部门周汇总。计数列由日表相加。headcount_eow、wip_eow、overdue_open_eow 取周日日终，不相加。dwell_hours 把 7 天同一状态的工作小时相加。中位数仍从明细算。';
COMMENT ON COLUMN obs.metric_weekly_dept.headcount_eow IS '周日在岗人数。';
COMMENT ON COLUMN obs.metric_weekly_dept.dwell_hours IS '一周内各状态工作小时之和。键为状态码，与日表相同。';

-- AI 日汇总。只统计 call_mode 为 LIVE 或 RECORD 的调用。REPLAY 与 MOCK 不写入这张表。
CREATE TABLE obs.metric_ai_daily (
    tenant_id           BIGINT        NOT NULL,
    stat_date           date          NOT NULL,
    dept_id             BIGINT        NOT NULL DEFAULT 0,
    feature             VARCHAR(24)   NOT NULL,
    model_final         VARCHAR(64)   NOT NULL,
    prompt_version      VARCHAR(32)   NOT NULL,
    release_channel     VARCHAR(12)   NOT NULL,
    trace_cnt           INT           NOT NULL DEFAULT 0,
    ok_cnt              INT           NOT NULL DEFAULT 0,
    error_cnt           INT           NOT NULL DEFAULT 0,
    degraded_cnt        INT           NOT NULL DEFAULT 0,
    accepted_cnt        INT           NOT NULL DEFAULT 0,
    modified_cnt        INT           NOT NULL DEFAULT 0,
    rejected_cnt        INT           NOT NULL DEFAULT 0,
    reverted_cnt        INT           NOT NULL DEFAULT 0,
    ignored_cnt         INT           NOT NULL DEFAULT 0,
    intervention_cnt    INT           NOT NULL DEFAULT 0,
    edit_ratio_p50      NUMERIC(5,4),
    llm_calls           INT           NOT NULL DEFAULT 0,
    cache_hits          INT           NOT NULL DEFAULT 0,
    tool_calls          INT           NOT NULL DEFAULT 0,
    tool_ok             INT           NOT NULL DEFAULT 0,
    tool_authz_denied   INT           NOT NULL DEFAULT 0,
    retrieval_calls     INT           NOT NULL DEFAULT 0,
    retrieval_empty     INT           NOT NULL DEFAULT 0,
    input_tokens        BIGINT        NOT NULL DEFAULT 0,
    output_tokens       BIGINT        NOT NULL DEFAULT 0,
    cost                NUMERIC(14,6) NOT NULL DEFAULT 0,
    saved_cost          NUMERIC(14,6) NOT NULL DEFAULT 0,
    latency_p50_ms      INT,
    latency_p95_ms      INT,
    ttft_p95_ms         INT,
    calculated_at       timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, stat_date, dept_id, feature, model_final, prompt_version, release_channel),
    CONSTRAINT chk_mad_feature CHECK (feature IN (
        'DECOMPOSE', 'DAILY_REPORT', 'RISK_ALERT', 'EFFICIENCY_REPORT', 'NLQ', 'EMBEDDING', 'EVAL'
    )),
    CONSTRAINT chk_mad_channel CHECK (release_channel IN ('stable', 'canary', 'shadow')),
    CONSTRAINT chk_mad_nonneg CHECK (
        trace_cnt >= 0 AND ok_cnt >= 0 AND error_cnt >= 0 AND degraded_cnt >= 0
        AND accepted_cnt >= 0 AND modified_cnt >= 0 AND rejected_cnt >= 0
        AND reverted_cnt >= 0 AND ignored_cnt >= 0 AND intervention_cnt >= 0
        AND llm_calls >= 0 AND cache_hits >= 0
        AND tool_calls >= 0 AND tool_ok >= 0 AND tool_authz_denied >= 0
        AND retrieval_calls >= 0 AND retrieval_empty >= 0
        AND input_tokens >= 0 AND output_tokens >= 0
        AND cost >= 0 AND saved_cost >= 0
    )
);

COMMENT ON TABLE obs.metric_ai_daily IS
    'AI 日汇总。dept_id = 0 表示系统或租户级任务。model_final 用逻辑名 CHAT / REASONER / RULE_TEMPLATE，不写具体型号。真实模型成功和费用只统计 call_mode 为 LIVE 或 RECORD 的行，REPLAY 与 MOCK 不进本表。';
COMMENT ON COLUMN obs.metric_ai_daily.model_final IS '逻辑名，不是网关配置里的实际型号。';
COMMENT ON COLUMN obs.metric_ai_daily.edit_ratio_p50 IS '当日修改幅度中位数。周中位数不要把这列再平均。';

CREATE INDEX idx_mad_feature ON obs.metric_ai_daily (tenant_id, feature, stat_date);

-- AI 周汇总只保留可以相加的列。延迟分位数和修改幅度中位数按周从 ai_trace 重算。
CREATE TABLE obs.metric_ai_weekly (
    tenant_id           BIGINT        NOT NULL,
    week_start          date          NOT NULL,
    dept_id             BIGINT        NOT NULL DEFAULT 0,
    feature             VARCHAR(24)   NOT NULL,
    model_final         VARCHAR(64)   NOT NULL,
    prompt_version      VARCHAR(32)   NOT NULL,
    release_channel     VARCHAR(12)   NOT NULL,
    trace_cnt           INT           NOT NULL DEFAULT 0,
    ok_cnt              INT           NOT NULL DEFAULT 0,
    error_cnt           INT           NOT NULL DEFAULT 0,
    degraded_cnt        INT           NOT NULL DEFAULT 0,
    accepted_cnt        INT           NOT NULL DEFAULT 0,
    modified_cnt        INT           NOT NULL DEFAULT 0,
    rejected_cnt        INT           NOT NULL DEFAULT 0,
    reverted_cnt        INT           NOT NULL DEFAULT 0,
    ignored_cnt         INT           NOT NULL DEFAULT 0,
    intervention_cnt    INT           NOT NULL DEFAULT 0,
    llm_calls           INT           NOT NULL DEFAULT 0,
    cache_hits          INT           NOT NULL DEFAULT 0,
    tool_calls          INT           NOT NULL DEFAULT 0,
    tool_ok             INT           NOT NULL DEFAULT 0,
    tool_authz_denied   INT           NOT NULL DEFAULT 0,
    retrieval_calls     INT           NOT NULL DEFAULT 0,
    retrieval_empty     INT           NOT NULL DEFAULT 0,
    input_tokens        BIGINT        NOT NULL DEFAULT 0,
    output_tokens       BIGINT        NOT NULL DEFAULT 0,
    cost                NUMERIC(14,6) NOT NULL DEFAULT 0,
    saved_cost          NUMERIC(14,6) NOT NULL DEFAULT 0,
    calculated_at       timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, week_start, dept_id, feature, model_final, prompt_version, release_channel),
    CONSTRAINT chk_maw_week_start CHECK (extract(isodow FROM week_start) = 1),
    CONSTRAINT chk_maw_feature CHECK (feature IN (
        'DECOMPOSE', 'DAILY_REPORT', 'RISK_ALERT', 'EFFICIENCY_REPORT', 'NLQ', 'EMBEDDING', 'EVAL'
    )),
    CONSTRAINT chk_maw_channel CHECK (release_channel IN ('stable', 'canary', 'shadow')),
    CONSTRAINT chk_maw_nonneg CHECK (
        trace_cnt >= 0 AND ok_cnt >= 0 AND error_cnt >= 0 AND degraded_cnt >= 0
        AND accepted_cnt >= 0 AND modified_cnt >= 0 AND rejected_cnt >= 0
        AND reverted_cnt >= 0 AND ignored_cnt >= 0 AND intervention_cnt >= 0
        AND llm_calls >= 0 AND cache_hits >= 0
        AND tool_calls >= 0 AND tool_ok >= 0 AND tool_authz_denied >= 0
        AND retrieval_calls >= 0 AND retrieval_empty >= 0
        AND input_tokens >= 0 AND output_tokens >= 0
        AND cost >= 0 AND saved_cost >= 0
    )
);

COMMENT ON TABLE obs.metric_ai_weekly IS
    'AI 周汇总，只放可加计数、token 和费用。没有 latency_p50_ms、latency_p95_ms、ttft_p95_ms、edit_ratio_p50，这些按周从明细重算。费用只加 call_mode 为 LIVE 或 RECORD 的行，REPLAY 与 MOCK 不加。';

-- 单个业务任务累计 AI 成本。上限 0.30 元来自设计文档，超限只告警一次。
CREATE TABLE obs.task_ai_cost (
    tenant_id           BIGINT        NOT NULL,
    task_id             BIGINT        NOT NULL,
    dept_id             BIGINT        NOT NULL,
    cost_total          NUMERIC(14,6) NOT NULL DEFAULT 0,
    cost_by_feature     JSONB         NOT NULL DEFAULT '{}'::jsonb,
    trace_count         INT           NOT NULL DEFAULT 0,
    limit_cny           NUMERIC(8,2)  NOT NULL DEFAULT 0.30,
    over_limit_at       timestamptz,
    updated_at          timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, task_id),
    CONSTRAINT chk_task_ai_cost_nonneg CHECK (cost_total >= 0 AND trace_count >= 0 AND limit_cny >= 0),
    CONSTRAINT chk_task_ai_cost_object CHECK (jsonb_typeof(cost_by_feature) = 'object')
);

COMMENT ON TABLE obs.task_ai_cost IS
    '任务全生命周期 AI 费用。拆解记在父任务上；日报按条目涉及的任务数分摊；效能报告不归因到任务。首次越过 limit_cny 时写 over_limit_at。只累计 call_mode 为 LIVE 或 RECORD 的费用，REPLAY 与 MOCK 不计入。';
COMMENT ON COLUMN obs.task_ai_cost.limit_cny IS '单个业务任务累计 AI 成本上限，设计文档初值 0.30 元。';

-- 跨租户费用。没有部门、用户、功能。不开 RLS，只靠授权。
CREATE TABLE obs.ops_cost_daily (
    tenant_id           BIGINT        NOT NULL,
    stat_date           date          NOT NULL,
    model               VARCHAR(64)   NOT NULL,
    quota_pool          VARCHAR(10)   NOT NULL,
    requests            INT           NOT NULL,
    cache_hits          INT           NOT NULL,
    input_tokens        BIGINT        NOT NULL,
    output_tokens       BIGINT        NOT NULL,
    cost                NUMERIC(14,6) NOT NULL,
    saved_cost          NUMERIC(14,6) NOT NULL,
    calculated_at       timestamptz   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, stat_date, model, quota_pool),
    CONSTRAINT chk_ops_cost_pool CHECK (quota_pool IN ('MANUAL', 'SCHEDULED')),
    CONSTRAINT chk_ops_cost_nonneg CHECK (
        requests >= 0 AND cache_hits >= 0 AND input_tokens >= 0 AND output_tokens >= 0
        AND cost >= 0 AND saved_cost >= 0
    )
);

COMMENT ON TABLE obs.ops_cost_daily IS
    '平台运营方唯一可读的费用表。没有 dept_id、user_id、feature。不开 RLS。只汇总 call_mode 为 LIVE 或 RECORD 的费用，REPLAY 与 MOCK 不进来。';
COMMENT ON COLUMN obs.ops_cost_daily.model IS '与 DeepSeek 账单对账用的模型名。这列留在库里，不作为链路上的展示名。';

SELECT obs.apply_tenant_rls('obs.metric_daily_user');
SELECT obs.apply_tenant_rls('obs.metric_daily_dept');
SELECT obs.apply_tenant_rls('obs.metric_weekly_user');
SELECT obs.apply_tenant_rls('obs.metric_weekly_dept');
SELECT obs.apply_tenant_rls('obs.metric_ai_daily');
SELECT obs.apply_tenant_rls('obs.metric_ai_weekly');
SELECT obs.apply_tenant_rls('obs.task_ai_cost');

GRANT SELECT, INSERT, UPDATE ON
    obs.work_calendar,
    obs.metric_daily_user,
    obs.metric_daily_dept,
    obs.metric_weekly_user,
    obs.metric_weekly_dept,
    obs.metric_ai_daily,
    obs.metric_ai_weekly,
    obs.task_ai_cost
TO tpm_app, obs_etl;

REVOKE ALL ON obs.ops_cost_daily FROM tpm_app;
GRANT SELECT, INSERT, UPDATE ON obs.ops_cost_daily TO obs_etl;
GRANT SELECT ON obs.ops_cost_daily TO obs_ops;
