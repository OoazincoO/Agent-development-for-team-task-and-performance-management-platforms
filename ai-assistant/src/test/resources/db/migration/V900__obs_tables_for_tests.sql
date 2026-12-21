-- 测试专用。生产迁移不建 obs.*。
-- 列定义复制自 #4 的 V102__llm_observability.sql，便于在 obs 迁移落地前跑集成测试。
-- 不增加 V102 没有的列。obs.ai_trace 与 obs.ai_span 的定义保持不变。
-- obs.llm_usage.repair_kind 与 call_mode 检查按 main 的 V204 放宽。
-- 这里给 ai_rw 的 obs 授权只存在于测试库；生产授权留到后端 V207。

CREATE SCHEMA IF NOT EXISTS obs;

CREATE TABLE obs.llm_usage (
    gateway_request_id  CHAR(26)      NOT NULL,
    tenant_id           BIGINT        NOT NULL,
    dept_id             BIGINT,
    user_id             BIGINT,
    trace_id            CHAR(32),
    span_id             CHAR(16),
    feature             VARCHAR(24)   NOT NULL,
    call_kind           VARCHAR(10)   NOT NULL DEFAULT 'CHAT',
    prompt_id           VARCHAR(64),
    prompt_version      VARCHAR(32),
    model_requested     VARCHAR(64)   NOT NULL,
    model_final         VARCHAR(64),
    logical_model       VARCHAR(16)   NOT NULL,
    actual_model        VARCHAR(64),
    thinking_mode       VARCHAR(10),
    model_config_version INT          NOT NULL,
    credential_id       BIGINT,
    credential_is_platform_default BOOLEAN,
    call_mode           VARCHAR(8)    NOT NULL DEFAULT 'LIVE',
    is_replay           BOOLEAN       GENERATED ALWAYS AS (call_mode = 'REPLAY') STORED,
    upstream_status     SMALLINT,
    price_band          VARCHAR(8),
    trigger_type        VARCHAR(12)   NOT NULL,
    user_action         VARCHAR(16),
    quota_pool          VARCHAR(10)   NOT NULL,
    attempt_count       SMALLINT      NOT NULL DEFAULT 1,
    input_tokens        INT           NOT NULL DEFAULT 0,
    prompt_cache_hit_tokens  INT      NOT NULL DEFAULT 0,
    prompt_cache_miss_tokens INT      NOT NULL DEFAULT 0,
    output_tokens       INT           NOT NULL DEFAULT 0,
    reasoning_tokens    INT,
    reasoning_content_returned BOOLEAN NOT NULL DEFAULT false,
    embed_input_count   INT,
    queue_ms            INT,
    repair_retries      SMALLINT      NOT NULL DEFAULT 0,
    repair_kind         VARCHAR(16),
    schema_valid        BOOLEAN,
    stream_repairing    BOOLEAN       NOT NULL DEFAULT false,
    cost_guard_triggered BOOLEAN      NOT NULL DEFAULT false,
    token_estimated     BOOLEAN       NOT NULL DEFAULT false,
    cacheable           BOOLEAN       NOT NULL DEFAULT true,
    cache_hit           BOOLEAN       NOT NULL DEFAULT false,
    cache_type          VARCHAR(12),
    saved_cost          NUMERIC(14,6) NOT NULL DEFAULT 0,
    degraded            BOOLEAN       NOT NULL DEFAULT false,
    degrade_reason      VARCHAR(32),
    rate_limited        BOOLEAN       NOT NULL DEFAULT false,
    price_id            BIGINT,
    cost                NUMERIC(14,6) NOT NULL DEFAULT 0,
    ttft_ms             INT,
    duration_ms         INT           NOT NULL,
    status              VARCHAR(12)   NOT NULL,
    error_code          VARCHAR(32),
    input_hash          CHAR(64),
    started_at          timestamptz   NOT NULL,
    PRIMARY KEY (tenant_id, gateway_request_id, started_at),
    CONSTRAINT chk_llm_usage_repair_retries CHECK (repair_retries BETWEEN 0 AND 1),
    CONSTRAINT chk_llm_usage_logical_model CHECK (
        logical_model IN ('CHAT', 'REASONER', 'EMBEDDING', 'RULE_TEMPLATE')
    ),
    CONSTRAINT chk_llm_usage_call_mode CHECK (call_mode IN ('LIVE', 'RECORD', 'REPLAY', 'MOCK')),
    CONSTRAINT chk_llm_usage_feature CHECK (feature IN (
        'DECOMPOSE', 'DAILY_REPORT', 'RISK_ALERT', 'EFFICIENCY_REPORT', 'NLQ', 'EMBEDDING', 'EVAL'
    )),
    CONSTRAINT chk_llm_usage_call_kind CHECK (call_kind IN ('CHAT', 'EMBEDDING')),
    CONSTRAINT chk_llm_usage_thinking_mode CHECK (
        thinking_mode IS NULL OR thinking_mode IN ('ENABLED', 'DISABLED')
    ),
    CONSTRAINT chk_llm_usage_trigger CHECK (trigger_type IN ('USER', 'SCHEDULE', 'EVENT')),
    CONSTRAINT chk_llm_usage_user_action CHECK (
        user_action IS NULL OR user_action IN ('GENERATE', 'REGENERATE')
    ),
    CONSTRAINT chk_llm_usage_pool CHECK (quota_pool IN ('MANUAL', 'SCHEDULED')),
    CONSTRAINT chk_llm_usage_price_band CHECK (
        price_band IS NULL OR price_band IN ('PEAK', 'OFF_PEAK', 'FLAT')
    ),
    CONSTRAINT chk_llm_usage_cache_type CHECK (
        cache_type IS NULL OR cache_type IN ('EXACT', 'SEMANTIC')
    ),
    CONSTRAINT chk_llm_usage_repair_kind CHECK (
        repair_kind IS NULL OR repair_kind IN ('SCHEMA', 'BUSINESS_RULE', 'BOTH')
    ),
    CONSTRAINT chk_llm_usage_degrade_reason CHECK (
        degrade_reason IS NULL OR degrade_reason IN (
            'RETRY_EXHAUSTED', 'FAST_MODEL', 'BACKUP_MODEL', 'QUOTA_90', 'QUOTA_100',
            'COST_GUARD', 'CIRCUIT_OPEN', 'UPSTREAM_AUTH', 'UPSTREAM_BALANCE', 'KEY_REVOKED'
        )
    ),
    CONSTRAINT chk_llm_usage_status CHECK (status IN ('OK', 'ERROR', 'REJECTED')),
    CONSTRAINT chk_llm_usage_tokens CHECK (
        input_tokens >= 0
        AND prompt_cache_hit_tokens >= 0
        AND prompt_cache_miss_tokens >= 0
        AND output_tokens >= 0
        AND input_tokens = prompt_cache_hit_tokens + prompt_cache_miss_tokens
        AND (reasoning_tokens IS NULL OR reasoning_tokens >= 0)
        AND (embed_input_count IS NULL OR embed_input_count >= 0)
    ),
    CONSTRAINT chk_llm_usage_money CHECK (cost >= 0 AND saved_cost >= 0),
    CONSTRAINT chk_llm_usage_replay_free CHECK (call_mode <> 'REPLAY' OR cost = 0),
    CONSTRAINT chk_llm_usage_attempt CHECK (attempt_count >= 1),
    CONSTRAINT chk_llm_usage_duration CHECK (
        duration_ms >= 0 AND (ttft_ms IS NULL OR ttft_ms >= 0)
    )
) PARTITION BY RANGE (started_at);

COMMENT ON TABLE obs.llm_usage IS
    '网关每次请求一行，含缓存命中。费用的唯一计量来源。没有 mode 列，也没有 Key 指纹或 credential_last4。真实模型成功看 degrade_reason IS NULL 且 status = OK 且 is_replay = false。';
COMMENT ON COLUMN obs.llm_usage.credential_id IS
    'llmgw.model_credential 的行 ID。只存 ID，不存 Key 的任何部分。';
COMMENT ON COLUMN obs.llm_usage.logical_model IS
    'CHAT 对话模型，REASONER 推理模型，另有 EMBEDDING 与 RULE_TEMPLATE。实际型号只放 actual_model。';
COMMENT ON COLUMN obs.llm_usage.actual_model IS
    '网关配置里的实际模型名，运行时读取。文档和代码不写死具体型号。';
COMMENT ON COLUMN obs.llm_usage.repair_retries IS
    'Schema 修复和业务规则修复合计，所有功能上限 1 次。';
COMMENT ON COLUMN obs.llm_usage.degrade_reason IS
    '降级原因。为空表示没有降级。不另设 mode 字段。CHECK 只用设计 §2.4 的十个码。PR #6 网关没有写出 PRIMARY_ERROR、PRIMARY_TIMEOUT、LATENCY。';
COMMENT ON COLUMN obs.llm_usage.is_replay IS '由 call_mode = REPLAY 生成。回放不计费，不进线上指标。';
COMMENT ON COLUMN obs.llm_usage.input_hash IS '规范化输入的 SHA-256。不存提示词原文。';

CREATE TABLE obs.llm_usage_2026_11 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2026-11-01 00:00:00+08') TO ('2026-12-01 00:00:00+08');
CREATE TABLE obs.llm_usage_2026_12 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2026-12-01 00:00:00+08') TO ('2027-01-01 00:00:00+08');
CREATE TABLE obs.llm_usage_2027_01 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2027-01-01 00:00:00+08') TO ('2027-02-01 00:00:00+08');
CREATE TABLE obs.llm_usage_2027_02 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2027-02-01 00:00:00+08') TO ('2027-03-01 00:00:00+08');

-- 设计示例里 idx_lu_trace 只有 trace_id。§2.1 要求索引以 tenant_id 打头，这里改成两列。
CREATE INDEX idx_lu_trace ON obs.llm_usage (tenant_id, trace_id);
CREATE INDEX idx_lu_cost ON obs.llm_usage (tenant_id, started_at, feature, model_final);
CREATE INDEX idx_lu_dept ON obs.llm_usage (tenant_id, dept_id, started_at);
CREATE INDEX idx_lu_cfg ON obs.llm_usage (tenant_id, model_config_version, started_at);

CREATE TABLE obs.ai_trace (
    trace_id            CHAR(32)      NOT NULL,
    tenant_id           BIGINT        NOT NULL,
    session_id          CHAR(26),
    feature             VARCHAR(24)   NOT NULL,
    trigger_type        VARCHAR(12)   NOT NULL,
    user_id             BIGINT,
    dept_id             BIGINT,
    role_code           VARCHAR(16),
    data_scope          VARCHAR(16),
    biz_task_id         BIGINT,
    biz_report_id       BIGINT,
    prompt_id           VARCHAR(64),
    prompt_version      VARCHAR(32),
    model_requested     VARCHAR(64),
    model_final         VARCHAR(64),
    model_config_version INT,
    is_replay           BOOLEAN       NOT NULL DEFAULT false,
    release_channel     VARCHAR(12)   NOT NULL DEFAULT 'stable',
    app_version         VARCHAR(32),
    llm_calls           SMALLINT      NOT NULL DEFAULT 0,
    tool_calls          SMALLINT      NOT NULL DEFAULT 0,
    retrieval_calls     SMALLINT      NOT NULL DEFAULT 0,
    input_tokens        INT           NOT NULL DEFAULT 0,
    output_tokens       INT           NOT NULL DEFAULT 0,
    total_cost          NUMERIC(14,6) NOT NULL DEFAULT 0,
    cache_hit_any       BOOLEAN       NOT NULL DEFAULT false,
    degraded            BOOLEAN       NOT NULL DEFAULT false,
    degrade_level       VARCHAR(16),
    simplified_flag_sent BOOLEAN,
    result_rendered_at  timestamptz,
    simplified_notice_shown_at timestamptz,
    ttft_ms             INT,
    duration_ms         INT,
    status              VARCHAR(12)   NOT NULL DEFAULT 'RUNNING',
    error_code          VARCHAR(32),
    timeout_kind        VARCHAR(8),
    error_span_id       CHAR(16),
    clarification_requested BOOLEAN   NOT NULL DEFAULT false,
    guardrail_blocked   BOOLEAN       NOT NULL DEFAULT false,
    draft_id            BIGINT,
    outcome             VARCHAR(12)   NOT NULL DEFAULT 'PENDING',
    outcome_at          timestamptz,
    edit_ratio          NUMERIC(5,4),
    started_at          timestamptz   NOT NULL,
    ended_at            timestamptz,
    PRIMARY KEY (tenant_id, trace_id, started_at),
    CONSTRAINT chk_ai_trace_feature CHECK (feature IN (
        'DECOMPOSE', 'DAILY_REPORT', 'RISK_ALERT', 'EFFICIENCY_REPORT', 'NLQ', 'EMBEDDING', 'EVAL'
    )),
    CONSTRAINT chk_ai_trace_trigger CHECK (trigger_type IN ('USER', 'SCHEDULE', 'EVENT')),
    CONSTRAINT chk_ai_trace_channel CHECK (release_channel IN ('stable', 'canary', 'shadow')),
    CONSTRAINT chk_ai_trace_status CHECK (status IN ('RUNNING', 'OK', 'ERROR', 'CANCELLED')),
    CONSTRAINT chk_ai_trace_outcome CHECK (outcome IN (
        'PENDING', 'ACCEPTED', 'MODIFIED', 'REJECTED', 'REVERTED', 'IGNORED', 'NA'
    )),
    CONSTRAINT chk_ai_trace_timeout CHECK (
        timeout_kind IS NULL OR timeout_kind IN ('total', 'idle', 'request')
    ),
    CONSTRAINT chk_ai_trace_degrade_level CHECK (
        degrade_level IS NULL OR degrade_level IN ('FAST_MODEL', 'RULE_TEMPLATE')
    ),
    CONSTRAINT chk_ai_trace_nonneg CHECK (
        llm_calls >= 0 AND tool_calls >= 0 AND retrieval_calls >= 0
        AND input_tokens >= 0 AND output_tokens >= 0 AND total_cost >= 0
        AND (ttft_ms IS NULL OR ttft_ms >= 0)
        AND (duration_ms IS NULL OR duration_ms >= 0)
        AND (edit_ratio IS NULL OR (edit_ratio >= 0 AND edit_ratio <= 1))
    )
) PARTITION BY RANGE (started_at);

COMMENT ON TABLE obs.ai_trace IS
    '一次 AI 功能调用。没有 mode 列。降级用 degraded 和 degrade_level。真实模型成功率以 llm_usage.degrade_reason 为准，见 v_llm_real_model_call。';
COMMENT ON COLUMN obs.ai_trace.model_final IS '逻辑名。规则兜底写 RULE_TEMPLATE。不写具体型号。';
COMMENT ON COLUMN obs.ai_trace.biz_task_id IS '关联业务任务。拆解记父任务。链路属性用它，Prometheus 不用 task_id 做标签。';
COMMENT ON COLUMN obs.ai_trace.degraded IS '发生降级时为 true。是否真实模型成功还要看 llm_usage.degrade_reason 是否为空。';

CREATE TABLE obs.ai_trace_2026_11 PARTITION OF obs.ai_trace
    FOR VALUES FROM ('2026-11-01 00:00:00+08') TO ('2026-12-01 00:00:00+08');
CREATE TABLE obs.ai_trace_2026_12 PARTITION OF obs.ai_trace
    FOR VALUES FROM ('2026-12-01 00:00:00+08') TO ('2027-01-01 00:00:00+08');
CREATE TABLE obs.ai_trace_2027_01 PARTITION OF obs.ai_trace
    FOR VALUES FROM ('2027-01-01 00:00:00+08') TO ('2027-02-01 00:00:00+08');
CREATE TABLE obs.ai_trace_2027_02 PARTITION OF obs.ai_trace
    FOR VALUES FROM ('2027-02-01 00:00:00+08') TO ('2027-03-01 00:00:00+08');

CREATE INDEX idx_at_feature ON obs.ai_trace (tenant_id, feature, started_at);
CREATE INDEX idx_at_task ON obs.ai_trace (tenant_id, biz_task_id) WHERE biz_task_id IS NOT NULL;
CREATE INDEX idx_at_pending ON obs.ai_trace (tenant_id, started_at) WHERE outcome = 'PENDING';

CREATE TABLE obs.ai_span (
    span_id             CHAR(16)      NOT NULL,
    trace_id            CHAR(32)      NOT NULL,
    parent_span_id      CHAR(16),
    tenant_id           BIGINT        NOT NULL,
    span_type           VARCHAR(12)   NOT NULL,
    name                VARCHAR(64)   NOT NULL,
    seq                 SMALLINT      NOT NULL,
    user_id             BIGINT,
    dept_id             BIGINT,
    feature             VARCHAR(24)   NOT NULL,
    gateway_request_id  CHAR(26),
    model               VARCHAR(64),
    prompt_version      VARCHAR(32),
    input_tokens        INT,
    output_tokens       INT,
    cost                NUMERIC(14,6),
    cache_hit           BOOLEAN,
    finish_reason       VARCHAR(16),
    tool_name           VARCHAR(64),
    tool_args_hash      CHAR(64),
    http_status         SMALLINT,
    rows_returned       INT,
    retrieval_mode      VARCHAR(12),
    top_k               SMALLINT,
    hit_count           SMALLINT,
    top_score           REAL,
    index_version       VARCHAR(32),
    status              VARCHAR(12)   NOT NULL,
    error_code          VARCHAR(32),
    error_message       VARCHAR(500),
    started_at          timestamptz   NOT NULL,
    duration_ms         INT           NOT NULL,
    attributes          JSONB         NOT NULL DEFAULT '{}'::jsonb,
    PRIMARY KEY (tenant_id, span_id, started_at),
    CONSTRAINT chk_ai_span_type CHECK (
        span_type IN ('llm', 'tool', 'retrieval', 'guardrail', 'draft', 'mq', 'http')
    ),
    CONSTRAINT chk_ai_span_feature CHECK (feature IN (
        'DECOMPOSE', 'DAILY_REPORT', 'RISK_ALERT', 'EFFICIENCY_REPORT', 'NLQ', 'EMBEDDING', 'EVAL'
    )),
    CONSTRAINT chk_ai_span_status CHECK (status IN ('OK', 'ERROR')),
    CONSTRAINT chk_ai_span_finish CHECK (
        finish_reason IS NULL OR finish_reason IN ('stop', 'length', 'tool_calls', 'content_filter')
    ),
    CONSTRAINT chk_ai_span_retrieval CHECK (
        retrieval_mode IS NULL OR retrieval_mode IN ('vector', 'fulltext', 'hybrid', 'rerank')
    ),
    CONSTRAINT chk_ai_span_nonneg CHECK (
        duration_ms >= 0
        AND (input_tokens IS NULL OR input_tokens >= 0)
        AND (output_tokens IS NULL OR output_tokens >= 0)
        AND (cost IS NULL OR cost >= 0)
        AND (rows_returned IS NULL OR rows_returned >= 0)
        AND (hit_count IS NULL OR hit_count >= 0)
    )
) PARTITION BY RANGE (started_at);

COMMENT ON TABLE obs.ai_span IS
    '链路中的一步。工具参数只存 tool_args_hash。error_message 和 attributes 不放提示词、模型输出、绩效数字和 Key。';
COMMENT ON COLUMN obs.ai_span.model IS '逻辑名：对话模型对应 CHAT，推理模型对应 REASONER。不写具体型号。';
COMMENT ON COLUMN obs.ai_span.tool_args_hash IS '工具参数的 SHA-256。参数明文不落库。';
COMMENT ON COLUMN obs.ai_span.attributes IS '非检索类属性。禁止提示词原文、输出原文、绩效数值、Key。';
COMMENT ON COLUMN obs.ai_span.name IS '例如 llm.chat、tool.get_task_stats、retrieval.hybrid。';

CREATE TABLE obs.ai_span_2026_11 PARTITION OF obs.ai_span
    FOR VALUES FROM ('2026-11-01 00:00:00+08') TO ('2026-12-01 00:00:00+08');
CREATE TABLE obs.ai_span_2026_12 PARTITION OF obs.ai_span
    FOR VALUES FROM ('2026-12-01 00:00:00+08') TO ('2027-01-01 00:00:00+08');
CREATE TABLE obs.ai_span_2027_01 PARTITION OF obs.ai_span
    FOR VALUES FROM ('2027-01-01 00:00:00+08') TO ('2027-02-01 00:00:00+08');
CREATE TABLE obs.ai_span_2027_02 PARTITION OF obs.ai_span
    FOR VALUES FROM ('2027-02-01 00:00:00+08') TO ('2027-03-01 00:00:00+08');

CREATE INDEX idx_as_trace ON obs.ai_span (tenant_id, trace_id, seq);
CREATE INDEX idx_as_type ON obs.ai_span (tenant_id, span_type, started_at);
CREATE INDEX idx_as_tool ON obs.ai_span (tenant_id, tool_name, started_at) WHERE span_type = 'tool';

-- 线上 L3。只有分数和原因码，没有理由、摘要、引用或任何自由文本列。

ALTER TABLE obs.llm_usage ENABLE ROW LEVEL SECURITY;
ALTER TABLE obs.llm_usage FORCE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_trace ENABLE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_trace FORCE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_span ENABLE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_span FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON obs.llm_usage
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);
CREATE POLICY tenant_isolation ON obs.ai_trace
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);
CREATE POLICY tenant_isolation ON obs.ai_span
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);

GRANT USAGE ON SCHEMA obs TO ai_rw;
GRANT SELECT, INSERT, UPDATE ON obs.llm_usage, obs.ai_trace, obs.ai_span TO ai_rw;
