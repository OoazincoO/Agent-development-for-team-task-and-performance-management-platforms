-- AI 调用、工具调用、网关计量、线上评审。
-- 原草稿 V102__llm_observability.sql，版本改为 V204。
-- 字段按设计文档 §2.4、§2.5 和 Q6：只用 credential_id，不记 Key 指纹或末四位。
-- 不建 mode 列。真实模型成功 = call_mode IN ('LIVE','RECORD') 且 degrade_reason IS NULL 且 status = OK。
-- REPLAY 与 MOCK 都要排除。不能只看 is_replay，MOCK 的 is_replay 是 false。
-- 线上评审只存分数和固定原因码。
-- 依据：效能度量设计 §2.4、§2.5、§6.2；AI 工程设计 Q6、Q7；eval/scorers/judge_codes.py。

-- 原因码和维度与 judge_codes.py 的线上允许范围一致。
-- 含个人指标的效能报告和查数不进线上 L3，这里直接拒绝这两个 feature。
CREATE OR REPLACE FUNCTION obs.online_eval_payload_ok(
    p_feature text,
    p_scores jsonb,
    p_reason_codes text[]
) RETURNS boolean
LANGUAGE plpgsql
IMMUTABLE
AS $$
DECLARE
    dim text;
    code text;
    dims text[];
    codes text[];
    n_dims int := 0;
    n_codes int := 0;
    distinct_codes int;
BEGIN
    IF p_scores IS NULL OR jsonb_typeof(p_scores) <> 'object' OR p_reason_codes IS NULL THEN
        RETURN false;
    END IF;

    IF p_feature = 'DECOMPOSE' THEN
        dims := ARRAY['completeness', 'actionability', 'granularity', 'estimate', 'reference_use'];
        codes := ARRAY['MISSING_SUBTASK', 'REDUNDANT_SUBTASK', 'GRANULARITY_OFF', 'ESTIMATE_UNREASONABLE',
                       'NOT_ACTIONABLE', 'REFERENCE_MISUSED', 'SHOULD_ASK_MORE_INFO'];
    ELSIF p_feature = 'DAILY_REPORT' THEN
        dims := ARRAY['accuracy', 'conciseness', 'plan'];
        codes := ARRAY['FABRICATED_ACTIVITY', 'MISSED_ACTIVITY', 'HOURS_MISMATCH', 'EVALUATIVE_LANGUAGE',
                       'BLOCKER_SPECULATION', 'PLAN_UNREASONABLE', 'VERBOSE'];
    ELSIF p_feature = 'RISK_ALERT' THEN
        dims := ARRAY['clarity', 'actionability'];
        codes := ARRAY['REASON_UNCLEAR', 'REASON_NOT_GROUNDED', 'LEVEL_MISJUDGED', 'ACTION_NOT_ACTIONABLE',
                       'PEER_COMPARISON', 'ITEM_MISMATCH'];
    ELSE
        RETURN false;
    END IF;

    FOR dim IN SELECT jsonb_object_keys(p_scores)
    LOOP
        n_dims := n_dims + 1;
        IF NOT (dim = ANY (dims)) THEN
            RETURN false;
        END IF;
        IF jsonb_typeof(p_scores -> dim) <> 'number' THEN
            RETURN false;
        END IF;
        IF (p_scores ->> dim) !~ '^[1-5]$' THEN
            RETURN false;
        END IF;
    END LOOP;

    IF n_dims < 1 OR n_dims > cardinality(dims) THEN
        RETURN false;
    END IF;

    FOREACH code IN ARRAY p_reason_codes
    LOOP
        n_codes := n_codes + 1;
        IF code IS NULL OR NOT (code = ANY (codes)) THEN
            RETURN false;
        END IF;
    END LOOP;

    IF n_codes > 5 THEN
        RETURN false;
    END IF;

    SELECT count(DISTINCT c) INTO distinct_codes FROM unnest(p_reason_codes) AS u(c);
    IF distinct_codes <> n_codes THEN
        RETURN false;
    END IF;

    RETURN true;
END;
$$;

REVOKE ALL ON FUNCTION obs.online_eval_payload_ok(text, jsonb, text[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION obs.online_eval_payload_ok(text, jsonb, text[]) TO tpm_app, obs_etl;

-- 网关 V1 和本文件都会 CREATE TABLE obs.llm_usage，历史表各自独立。
-- 没有这张表：按下面的分区定义创建，repair_kind 为 VARCHAR(16)。
-- 已有非分区表（网关最小表）：改名为 llm_usage_legacy，避开会撞名的索引和主键，再建分区表，拷贝后核对行数并删掉旧表。
-- 拷贝时 logical_model 用 upper()（chat/reasoner/rule_template → CHAT/REASONER/RULE_TEMPLATE），call_mode 原样保留，MOCK 不改写。
-- 已经是分区表：不重建。
-- 索引、RLS、授权和 obs.v_llm_real_model_call 都在拷贝之后。
DO $prep$
DECLARE
    relkind "char";
    idx_name text;
    con_name text;
BEGIN
    SELECT c.relkind INTO relkind
    FROM pg_class c
    JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = 'obs'
      AND c.relname = 'llm_usage'
      AND c.relkind IN ('r', 'p');

    IF relkind IS NULL OR relkind = 'p' THEN
        RETURN;
    END IF;

    ALTER TABLE obs.llm_usage RENAME TO llm_usage_legacy;

    FOR idx_name IN
        SELECT ic.relname
        FROM pg_index i
        JOIN pg_class ic ON ic.oid = i.indexrelid
        JOIN pg_class tc ON tc.oid = i.indrelid
        JOIN pg_namespace n ON n.oid = tc.relnamespace
        WHERE n.nspname = 'obs'
          AND tc.relname = 'llm_usage_legacy'
          AND ic.relname IN ('idx_lu_trace', 'idx_lu_cfg', 'llm_usage_pkey')
    LOOP
        EXECUTE format('ALTER INDEX obs.%I RENAME TO %I', idx_name, idx_name || '_legacy');
    END LOOP;

    FOR con_name IN
        SELECT con.conname
        FROM pg_constraint con
        WHERE con.conrelid = 'obs.llm_usage_legacy'::regclass
          AND con.conname IN ('llm_usage_pkey', 'idx_lu_trace', 'idx_lu_cfg')
    LOOP
        EXECUTE format(
            'ALTER TABLE obs.llm_usage_legacy RENAME CONSTRAINT %I TO %I',
            con_name,
            con_name || '_legacy'
        );
    END LOOP;
END
$prep$;

CREATE TABLE IF NOT EXISTS obs.llm_usage (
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
    -- BUSINESS_RULE 有 13 个字符，VARCHAR(12) 写不进去。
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
    '网关每次请求一行，含缓存命中。费用的唯一计量来源。没有 mode 列，也没有 Key 指纹或 credential_last4。真实模型成功和费用只认 call_mode 为 LIVE 或 RECORD，且真实模型成功还要 degrade_reason 为空、status = OK。不能只看 is_replay，MOCK 也会被算进去。';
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
COMMENT ON COLUMN obs.llm_usage.is_replay IS
    '由 call_mode = REPLAY 生成。回放不计费。MOCK 的 is_replay 为 false，真实模型成功和费用仍要限制 call_mode 为 LIVE 或 RECORD。';
COMMENT ON COLUMN obs.llm_usage.input_hash IS '规范化输入的 SHA-256。不存提示词原文。';

CREATE TABLE IF NOT EXISTS obs.llm_usage_2026_11 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2026-11-01 00:00:00+08') TO ('2026-12-01 00:00:00+08');
CREATE TABLE IF NOT EXISTS obs.llm_usage_2026_12 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2026-12-01 00:00:00+08') TO ('2027-01-01 00:00:00+08');
CREATE TABLE IF NOT EXISTS obs.llm_usage_2027_01 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2027-01-01 00:00:00+08') TO ('2027-02-01 00:00:00+08');
CREATE TABLE IF NOT EXISTS obs.llm_usage_2027_02 PARTITION OF obs.llm_usage
    FOR VALUES FROM ('2027-02-01 00:00:00+08') TO ('2027-03-01 00:00:00+08');

-- 旧表若存在，在索引、RLS、授权和视图之前拷贝。新列走默认值。repair_kind 写入 VARCHAR(16) 的新表。
DO $copy$
DECLARE
    legacy_count bigint;
    adopted_count bigint;
BEGIN
    IF to_regclass('obs.llm_usage_legacy') IS NULL THEN
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1
        FROM obs.llm_usage_legacy
        WHERE started_at < TIMESTAMPTZ '2026-11-01 00:00:00+08'
           OR started_at >= TIMESTAMPTZ '2027-03-01 00:00:00+08'
    ) THEN
        RAISE EXCEPTION 'obs.llm_usage_legacy 的 started_at 超出预建分区 2026-11 到 2027-02';
    END IF;

    INSERT INTO obs.llm_usage (
        gateway_request_id, tenant_id, dept_id, user_id, trace_id,
        feature, prompt_id, prompt_version, model_requested, model_final,
        logical_model, actual_model, thinking_mode, model_config_version,
        credential_id, credential_is_platform_default, call_mode,
        upstream_status, price_band, trigger_type, user_action, quota_pool,
        attempt_count, input_tokens, prompt_cache_hit_tokens, prompt_cache_miss_tokens,
        output_tokens, reasoning_tokens, reasoning_content_returned,
        repair_retries, repair_kind, schema_valid, stream_repairing,
        cost_guard_triggered, token_estimated, cacheable, cache_hit,
        degraded, degrade_reason, cost, duration_ms, status, error_code,
        input_hash, started_at
    )
    SELECT
        gateway_request_id, tenant_id, dept_id, user_id, trace_id,
        feature, prompt_id, prompt_version, model_requested, model_final,
        upper(logical_model), actual_model, thinking_mode, model_config_version,
        credential_id, credential_is_platform_default, call_mode,
        upstream_status, price_band, trigger_type, user_action, quota_pool,
        attempt_count, input_tokens, prompt_cache_hit_tokens, prompt_cache_miss_tokens,
        output_tokens, reasoning_tokens, reasoning_content_returned,
        repair_retries, repair_kind, schema_valid, stream_repairing,
        cost_guard_triggered, token_estimated, cacheable, cache_hit,
        degraded, degrade_reason, cost, duration_ms, status, error_code,
        input_hash, started_at
    FROM obs.llm_usage_legacy;

    SELECT count(*) INTO legacy_count FROM obs.llm_usage_legacy;
    SELECT count(*) INTO adopted_count FROM obs.llm_usage;
    IF adopted_count <> legacy_count THEN
        RAISE EXCEPTION 'obs.llm_usage 接管后行数 % 与旧表 % 不一致', adopted_count, legacy_count;
    END IF;

    DROP TABLE obs.llm_usage_legacy;
END
$copy$;

-- 设计示例里 idx_lu_trace 只有 trace_id。§2.1 要求索引以 tenant_id 打头，这里改成两列。
CREATE INDEX IF NOT EXISTS idx_lu_trace ON obs.llm_usage (tenant_id, trace_id);
CREATE INDEX IF NOT EXISTS idx_lu_cost ON obs.llm_usage (tenant_id, started_at, feature, model_final);
CREATE INDEX IF NOT EXISTS idx_lu_dept ON obs.llm_usage (tenant_id, dept_id, started_at);
CREATE INDEX IF NOT EXISTS idx_lu_cfg ON obs.llm_usage (tenant_id, model_config_version, started_at);

CREATE OR REPLACE VIEW obs.v_llm_real_model_call
WITH (security_invoker = true, security_barrier = true) AS
SELECT
    tenant_id,
    gateway_request_id,
    trace_id,
    feature,
    logical_model,
    started_at,
    status,
    degrade_reason,
    is_replay,
    (
        call_mode IN ('LIVE', 'RECORD')
        AND degrade_reason IS NULL
        AND status = 'OK'
    ) AS real_model_ok
FROM obs.llm_usage;

COMMENT ON VIEW obs.v_llm_real_model_call IS
    'A17 真实模型成功的行级判定。real_model_ok 仅在 call_mode 为 LIVE 或 RECORD、degrade_reason 为空且 status = OK 时为真。MOCK 和 REPLAY 都不是真实模型成功。视图没有 mode 列。';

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
    '一次 AI 功能调用。没有 mode 列。降级用 degraded 和 degrade_level。真实模型成功率见 v_llm_real_model_call：call_mode 为 LIVE 或 RECORD，且 degrade_reason 为空，且 status = OK。';
COMMENT ON COLUMN obs.ai_trace.model_final IS '逻辑名。规则兜底写 RULE_TEMPLATE。不写具体型号。';
COMMENT ON COLUMN obs.ai_trace.biz_task_id IS '关联业务任务。拆解记父任务。链路属性用它，Prometheus 不用 task_id 做标签。';
COMMENT ON COLUMN obs.ai_trace.degraded IS
    '发生降级时为 true。是否真实模型成功还要看 llm_usage：call_mode 为 LIVE 或 RECORD，degrade_reason 为空，且 status = OK。';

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
CREATE TABLE obs.online_eval_score (
    tenant_id            BIGINT       NOT NULL,
    trace_id             CHAR(32)     NOT NULL,
    feature              VARCHAR(24)  NOT NULL,
    prompt_version       VARCHAR(32)  NOT NULL,
    logical_model        VARCHAR(16)  NOT NULL,
    scores               JSONB        NOT NULL,
    reason_codes         TEXT[]       NOT NULL DEFAULT '{}',
    judge_prompt_version VARCHAR(32)  NOT NULL,
    created_at           timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, trace_id),
    CONSTRAINT chk_online_eval_model CHECK (logical_model IN ('CHAT', 'REASONER')),
    CONSTRAINT chk_online_eval_payload CHECK (
        obs.online_eval_payload_ok(feature, scores, reason_codes)
    )
);

COMMENT ON TABLE obs.online_eval_score IS
    '线上 L3 评审结果。只存各维度 1–5 分和固定原因码。评审输入输出不落库。效能报告和绩效类查数不进这张表。';
COMMENT ON COLUMN obs.online_eval_score.scores IS
    'JSON 对象，键是该功能的评分维度，值是 1 到 5 的整数。不能带文本。';
COMMENT ON COLUMN obs.online_eval_score.reason_codes IS
    '固定原因码，每个功能 6 或 7 个，单次最多 5 个。枚举外的值由约束拒绝。';
COMMENT ON COLUMN obs.online_eval_score.logical_model IS
    '评审所用逻辑名，CHAT 或 REASONER。界面上对应对话模型或推理模型。';

CREATE INDEX idx_oes_feature ON obs.online_eval_score (tenant_id, feature, created_at);

-- 用户显式反馈。不是线上评审表。edit_ratio 给修改幅度用。
CREATE TABLE obs.ai_feedback (
    id                  BIGINT        PRIMARY KEY,
    tenant_id           BIGINT        NOT NULL,
    trace_id            CHAR(32)      NOT NULL,
    draft_id            BIGINT,
    user_id             BIGINT        NOT NULL,
    feedback_type       VARCHAR(16)   NOT NULL,
    outcome             VARCHAR(12),
    rating              SMALLINT,
    edit_ratio          NUMERIC(5,4),
    reason_tags         VARCHAR(128),
    comment_masked      VARCHAR(500),
    created_at          timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_feedback_type CHECK (
        feedback_type IN ('OUTCOME', 'RATING', 'REPORT_USEFUL', 'ALERT_FEEDBACK')
    ),
    CONSTRAINT chk_ai_feedback_outcome CHECK (
        outcome IS NULL OR outcome IN (
            'PENDING', 'ACCEPTED', 'MODIFIED', 'REJECTED', 'REVERTED', 'IGNORED', 'NA'
        )
    ),
    CONSTRAINT chk_ai_feedback_rating CHECK (rating IS NULL OR rating IN (-1, 1)),
    CONSTRAINT chk_ai_feedback_edit CHECK (
        edit_ratio IS NULL OR (edit_ratio >= 0 AND edit_ratio <= 1)
    )
);

COMMENT ON TABLE obs.ai_feedback IS
    '用户显式反馈。线上评审不要写到这张表。comment_masked 只放已经脱敏的短评，不放提示词和绩效原文。';
COMMENT ON COLUMN obs.ai_feedback.comment_masked IS '已脱敏短评。不是评审理由。';
COMMENT ON COLUMN obs.ai_feedback.edit_ratio IS '首次保存时的修改幅度，0 到 1。可观测侧不保存草稿正文。';

CREATE INDEX idx_fb_trace ON obs.ai_feedback (tenant_id, trace_id);

SELECT obs.apply_tenant_rls_tree('obs.llm_usage');
SELECT obs.apply_tenant_rls_tree('obs.ai_trace');
SELECT obs.apply_tenant_rls_tree('obs.ai_span');
SELECT obs.apply_tenant_rls('obs.online_eval_score');
SELECT obs.apply_tenant_rls('obs.ai_feedback');

GRANT SELECT, INSERT ON obs.llm_usage, obs.ai_trace, obs.ai_span, obs.online_eval_score TO tpm_app, obs_etl;
GRANT SELECT, INSERT, UPDATE ON obs.ai_trace, obs.ai_feedback TO tpm_app, obs_etl;
GRANT SELECT ON obs.v_llm_real_model_call TO tpm_app, obs_etl;

DO $$
DECLARE
    parent regclass;
    child regclass;
BEGIN
    FOREACH parent IN ARRAY ARRAY['obs.llm_usage', 'obs.ai_trace', 'obs.ai_span']::regclass[]
    LOOP
        FOR child IN
            SELECT inhrelid::regclass FROM pg_inherits WHERE inhparent = parent
        LOOP
            EXECUTE format('GRANT SELECT, INSERT ON %s TO tpm_app, obs_etl', child);
        END LOOP;
    END LOOP;
    -- ai_trace 结束时要回写状态、费用和采纳结果。
    FOR child IN
        SELECT inhrelid::regclass FROM pg_inherits WHERE inhparent = 'obs.ai_trace'::regclass
    LOOP
        EXECUTE format('GRANT UPDATE ON %s TO tpm_app, obs_etl', child);
    END LOOP;
END $$;
