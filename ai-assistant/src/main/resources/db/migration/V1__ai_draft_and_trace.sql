-- AI 助手服务自有表。不创建、不写入 biz.*。
-- 草稿状态采用《AI 助手工具层编排与 RAG 检索服务设计》§5.1：
--   PENDING / CONFIRMED / MODIFIED / DISCARDED / EXPIRED / COMMIT_FAILED / REVERTED
-- obs.ai_trace / obs.ai_span / obs.llm_usage 由 #4 的 V102 定义，本迁移不建。
-- ai_rw：本服务登录角色，NOBYPASSRLS，只写 ai schema。
-- ai_ro：安全迁移里的只读角色，本服务不使用、不授权。
-- ai_job：NOLOGIN、NOBYPASSRLS，仅调度器 SET ROLE 后执行 ai.expire_due_drafts()。
-- 不记 Key、Key 指纹或模型原文。

CREATE SCHEMA IF NOT EXISTS ai;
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

CREATE TABLE ai.known_tenant (
    tenant_id BIGINT PRIMARY KEY
);

CREATE FUNCTION ai.remember_tenant()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, ai
AS $$
BEGIN
    INSERT INTO ai.known_tenant (tenant_id) VALUES (NEW.tenant_id)
    ON CONFLICT DO NOTHING;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_draft_remember_tenant
    BEFORE INSERT ON ai.draft
    FOR EACH ROW
    EXECUTE FUNCTION ai.remember_tenant();

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_job') THEN
    CREATE ROLE ai_job NOLOGIN NOBYPASSRLS;
  ELSE
    ALTER ROLE ai_job WITH NOLOGIN NOBYPASSRLS;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_scheduler') THEN
    CREATE ROLE ai_scheduler LOGIN PASSWORD '${aiJobPassword}' NOINHERIT NOBYPASSRLS;
  ELSE
    ALTER ROLE ai_scheduler WITH LOGIN PASSWORD '${aiJobPassword}' NOINHERIT NOBYPASSRLS;
  END IF;
END
$$;

GRANT ai_job TO ai_scheduler;
DO $$
BEGIN
  EXECUTE format('GRANT CONNECT ON DATABASE %I TO ai_scheduler', current_database());
END
$$;

-- 属主是 NOBYPASSRLS 的 ai_job，不能靠超级用户绕过 RLS。
-- 按 known_tenant 逐个租户 set_config 后再更新。
CREATE FUNCTION ai.expire_due_drafts()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, ai
AS $$
DECLARE
    r record;
    n integer := 0;
    one integer;
BEGIN
    FOR r IN SELECT tenant_id FROM ai.known_tenant LOOP
        PERFORM set_config('app.tenant_id', r.tenant_id::text, true);
        INSERT INTO ai.outbox_event (tenant_id, event_type, aggregate_id, payload, trace_id)
        SELECT d.tenant_id, 'ai.draft.expired', d.id,
               jsonb_build_object('draft_id', d.id, 'expired_at', now(), 'exchange', 'biz.events', 'routing_key', 'ai.draft.expired'),
               d.trace_id
        FROM ai.draft d
        WHERE d.status = 'PENDING' AND d.expires_at <= now();

        UPDATE ai.draft
           SET status = 'EXPIRED', decided_at = now()
         WHERE status = 'PENDING' AND expires_at <= now();
        GET DIAGNOSTICS one = ROW_COUNT;
        n := n + one;
    END LOOP;
    RETURN n;
END;
$$;

ALTER FUNCTION ai.expire_due_drafts() OWNER TO ai_job;
REVOKE ALL ON FUNCTION ai.expire_due_drafts() FROM PUBLIC;
REVOKE ALL ON FUNCTION ai.expire_due_drafts() FROM ai_rw;
GRANT EXECUTE ON FUNCTION ai.expire_due_drafts() TO ai_job;

ALTER TABLE ai.draft ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai.draft FORCE ROW LEVEL SECURITY;
ALTER TABLE ai.outbox_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai.outbox_event FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON ai.draft
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);
CREATE POLICY tenant_isolation ON ai.outbox_event
    USING (tenant_id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);

GRANT USAGE ON SCHEMA ai TO ai_rw, ai_job;
GRANT SELECT, INSERT, UPDATE ON ai.draft TO ai_rw;
GRANT SELECT, UPDATE ON ai.draft TO ai_job;
GRANT INSERT ON ai.known_tenant TO ai_rw;
GRANT SELECT ON ai.known_tenant TO ai_job;
GRANT SELECT, INSERT, UPDATE ON ai.outbox_event TO ai_rw;
GRANT INSERT ON ai.outbox_event TO ai_job;
GRANT USAGE, SELECT ON SEQUENCE ai.outbox_event_id_seq TO ai_rw, ai_job;
