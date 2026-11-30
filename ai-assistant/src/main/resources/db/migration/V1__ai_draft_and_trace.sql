-- AI 助手服务自有表。不创建、不写入 biz.*。
-- 草稿状态采用《AI 助手工具层编排与 RAG 检索服务设计》§5.1：
--   PENDING / CONFIRMED / MODIFIED / DISCARDED / EXPIRED / COMMIT_FAILED / REVERTED
-- 指标 outcome 另记在 obs.ai_trace.outcome（ACCEPTED / MODIFIED / REJECTED / REVERTED / IGNORED / EXPIRED）。
-- trace 对齐可观测文档 Q6：model_config_version、repair_retries、degrade_reason、logical_model。
-- 不建 mode 列，不记 Key、Key 指纹或模型原文。
-- 生产环境的按月分区以可观测性文档为准；骨架使用普通表，便于在官方 postgres:16 上跑通。

CREATE SCHEMA IF NOT EXISTS ai;
CREATE SCHEMA IF NOT EXISTS obs;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_rw') THEN
    CREATE ROLE ai_rw LOGIN PASSWORD '${aiRwPassword}' NOBYPASSRLS;
  ELSE
    ALTER ROLE ai_rw WITH LOGIN PASSWORD '${aiRwPassword}' NOBYPASSRLS;
  END IF;
END
$$;

DO $$
BEGIN
  EXECUTE format('GRANT CONNECT ON DATABASE %I TO ai_rw', current_database());
  EXECUTE format('GRANT TEMP ON DATABASE %I TO ai_rw', current_database());
END
$$;

CREATE TABLE ai.draft (
    tenant_id            BIGINT        NOT NULL,
    id                   BIGINT        NOT NULL,
    feature              VARCHAR(32)   NOT NULL,
    owner_id             BIGINT        NOT NULL,
    target_type          TEXT,
    target_id            BIGINT,
    content              JSONB         NOT NULL,
    schema_ver           TEXT,
    prompt_version       TEXT,
    model                TEXT,
    trace_id             CHAR(32)      NOT NULL,
    status               VARCHAR(16)   NOT NULL,
    idempotency_key      TEXT          NOT NULL,
    idempotency_version  INT           NOT NULL DEFAULT 1,
    applied_refs         JSONB,
    edit_ratio           NUMERIC(5,4),
    edit_detail          JSONB,
    repair_retries       SMALLINT      NOT NULL DEFAULT 0 CHECK (repair_retries <= 1),
    degrade_reason       VARCHAR(32),
    warnings             JSONB         NOT NULL DEFAULT '[]'::jsonb,
    version              INT           NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    decided_at           TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ   NOT NULL,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, idempotency_key),
    CONSTRAINT draft_status_chk CHECK (status IN (
        'PENDING', 'CONFIRMED', 'MODIFIED', 'DISCARDED', 'EXPIRED', 'COMMIT_FAILED', 'REVERTED'
    ))
);

CREATE INDEX idx_draft_owner ON ai.draft (tenant_id, owner_id, created_at DESC);
CREATE INDEX idx_draft_expire ON ai.draft (expires_at) WHERE status = 'PENDING';

CREATE TABLE ai.outbox_event (
    id            BIGSERIAL     PRIMARY KEY,
    tenant_id     BIGINT        NOT NULL,
    event_type    TEXT          NOT NULL,
    aggregate_id  BIGINT,
    payload       JSONB         NOT NULL,
    trace_id      CHAR(32),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ
);

CREATE INDEX idx_ai_outbox_unpub ON ai.outbox_event (id) WHERE published_at IS NULL;

CREATE TABLE obs.ai_trace (
    trace_id                 CHAR(32)      NOT NULL,
    tenant_id                BIGINT        NOT NULL,
    feature                  VARCHAR(24)   NOT NULL,
    trigger_type             VARCHAR(12)   NOT NULL,
    user_id                  BIGINT,
    dept_id                  BIGINT,
    role_code                VARCHAR(16),
    data_scope               VARCHAR(16),
    biz_task_id              BIGINT,
    prompt_id                VARCHAR(64),
    prompt_version           VARCHAR(32),
    model_requested          VARCHAR(64),
    model_final              VARCHAR(64),
    model_config_version     INT,
    logical_model            VARCHAR(32),
    repair_retries           SMALLINT      NOT NULL DEFAULT 0 CHECK (repair_retries <= 1),
    repair_kind              VARCHAR(16),
    degrade_reason           VARCHAR(32),
    degraded                 BOOLEAN       NOT NULL DEFAULT false,
    degrade_level            VARCHAR(16),
    simplified_flag_sent     BOOLEAN,
    is_replay                BOOLEAN       NOT NULL DEFAULT false,
    llm_calls                SMALLINT      NOT NULL DEFAULT 0,
    tool_calls               SMALLINT      NOT NULL DEFAULT 0,
    input_tokens             INT           NOT NULL DEFAULT 0,
    output_tokens            INT           NOT NULL DEFAULT 0,
    prompt_cache_hit_tokens  INT           NOT NULL DEFAULT 0,
    prompt_cache_miss_tokens INT           NOT NULL DEFAULT 0,
    total_cost               NUMERIC(14,6) NOT NULL DEFAULT 0,
    input_hash               CHAR(64),
    ttft_ms                  INT,
    duration_ms              INT,
    status                   VARCHAR(12)   NOT NULL,
    error_code               VARCHAR(32),
    timeout_kind             VARCHAR(8),
    guardrail_suspect        BOOLEAN       NOT NULL DEFAULT false,
    guardrail_blocked        BOOLEAN       NOT NULL DEFAULT false,
    draft_id                 BIGINT,
    outcome                  VARCHAR(12)   NOT NULL DEFAULT 'PENDING',
    outcome_at               TIMESTAMPTZ,
    edit_ratio               NUMERIC(5,4),
    started_at               TIMESTAMPTZ   NOT NULL DEFAULT now(),
    ended_at                 TIMESTAMPTZ,
    attributes               JSONB         NOT NULL DEFAULT '{}'::jsonb,
    PRIMARY KEY (tenant_id, trace_id)
);

CREATE INDEX idx_at_feature ON obs.ai_trace (tenant_id, feature, started_at);
CREATE INDEX idx_at_task ON obs.ai_trace (tenant_id, biz_task_id) WHERE biz_task_id IS NOT NULL;

CREATE TABLE obs.ai_span (
    span_id             CHAR(16)      NOT NULL,
    trace_id            CHAR(32)      NOT NULL,
    parent_span_id      CHAR(16),
    tenant_id           BIGINT        NOT NULL,
    span_type           VARCHAR(12)   NOT NULL,
    name                VARCHAR(64)   NOT NULL,
    seq                 SMALLINT      NOT NULL,
    feature             VARCHAR(24)   NOT NULL,
    gateway_request_id  VARCHAR(32),
    model               VARCHAR(64),
    prompt_version      VARCHAR(32),
    input_tokens        INT,
    output_tokens       INT,
    cost                NUMERIC(14,6),
    cache_hit           BOOLEAN,
    tool_name           VARCHAR(64),
    tool_args_hash      CHAR(64),
    http_status         SMALLINT,
    rows_returned       INT,
    status              VARCHAR(12)   NOT NULL,
    error_code          VARCHAR(32),
    started_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    duration_ms         INT           NOT NULL,
    attributes          JSONB         NOT NULL DEFAULT '{}'::jsonb,
    PRIMARY KEY (tenant_id, span_id)
);

CREATE INDEX idx_as_trace ON obs.ai_span (trace_id, seq);

ALTER TABLE ai.draft ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai.draft FORCE ROW LEVEL SECURITY;
ALTER TABLE ai.outbox_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai.outbox_event FORCE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_trace ENABLE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_trace FORCE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_span ENABLE ROW LEVEL SECURITY;
ALTER TABLE obs.ai_span FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON ai.draft
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);
CREATE POLICY tenant_isolation ON ai.outbox_event
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);
CREATE POLICY tenant_isolation ON obs.ai_trace
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);
CREATE POLICY tenant_isolation ON obs.ai_span
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);

CREATE OR REPLACE FUNCTION ai.expire_due_drafts()
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ai, pg_temp
AS $$
DECLARE
    n INTEGER;
BEGIN
    INSERT INTO ai.outbox_event (tenant_id, event_type, aggregate_id, payload, trace_id)
    SELECT d.tenant_id, 'ai.draft.expired', d.id,
           jsonb_build_object('draft_id', d.id, 'expired_at', now()),
           d.trace_id
    FROM ai.draft d
    WHERE d.status = 'PENDING' AND d.expires_at <= now();

    UPDATE ai.draft
       SET status = 'EXPIRED', decided_at = now()
     WHERE status = 'PENDING' AND expires_at <= now();
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END;
$$;

REVOKE ALL ON FUNCTION ai.expire_due_drafts() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ai.expire_due_drafts() TO ai_rw;

GRANT USAGE ON SCHEMA ai, obs TO ai_rw;
GRANT SELECT, INSERT, UPDATE ON ai.draft TO ai_rw;
GRANT SELECT, INSERT, UPDATE ON ai.outbox_event TO ai_rw;
GRANT USAGE, SELECT ON SEQUENCE ai.outbox_event_id_seq TO ai_rw;
GRANT SELECT, INSERT, UPDATE ON obs.ai_trace TO ai_rw;
GRANT SELECT, INSERT, UPDATE ON obs.ai_span TO ai_rw;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'obs_etl') THEN
    CREATE ROLE obs_etl NOLOGIN NOBYPASSRLS;
  END IF;
END
$$;

CREATE OR REPLACE VIEW obs.v_draft_outcome
WITH (security_barrier = true) AS
SELECT d.tenant_id,
       d.id AS draft_id,
       d.trace_id,
       d.feature,
       d.owner_id,
       d.target_type,
       d.target_id,
       d.status,
       d.created_at,
       d.decided_at,
       d.expires_at,
       CASE
         WHEN d.status = 'PENDING' AND now() >= d.created_at + interval '24 hours' THEN 'IGNORED'
         WHEN d.status = 'EXPIRED' THEN 'EXPIRED'
         ELSE d.status
       END AS metric_status,
       (d.decided_at IS NOT NULL AND d.decided_at < d.created_at + interval '24 hours') AS decided_within_24h
FROM ai.draft d;

REVOKE ALL ON ai.draft FROM obs_etl;
GRANT SELECT ON obs.v_draft_outcome TO obs_etl;
ALTER VIEW obs.v_draft_outcome OWNER TO ai_rw;
