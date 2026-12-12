-- 任务与日报等领域事件落库表。统计服务消费 Outbox / 前端埋点后写入。
-- 不建 biz.task、biz.task_transition、biz.task_due_change、biz.outbox_event、biz.task_dependency。
-- 历史表和改期表由架构师放在 backend/app/src/main/resources/db/migration 的 V1–V99。
-- 原草稿 V100__task_state_events.sql。版本改为 V202：必须排在 V201 之后，因为 obs_ops 由 V200 创建。
-- 统计 SQL 引用 biz.task_transition（待验收码 PENDING_ACCEPT）和 biz.task_due_change。
-- 依据：docs/observability/效能度量与可观测性设计.md §2.1、§2.3。

CREATE SCHEMA IF NOT EXISTS obs;

-- obs_owner、tpm_app、obs_etl 不存在才创建，NOLOGIN、NOBYPASSRLS，不设口令。
-- obs_ops 只由 V200__audit_append_only_hash_chain.sql 创建，这里不创建。
-- 不依赖 db/migration-drafts/roles.sql。写法与 V201 的幂等建角色相同。
DO $body$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'obs_owner') THEN
        CREATE ROLE obs_owner NOLOGIN NOBYPASSRLS;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tpm_app') THEN
        CREATE ROLE tpm_app NOLOGIN NOBYPASSRLS;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'obs_etl') THEN
        CREATE ROLE obs_etl NOLOGIN NOBYPASSRLS;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'obs_ops') THEN
        RAISE EXCEPTION '缺少角色 obs_ops。该角色由 V200__audit_append_only_hash_chain.sql 创建，请先执行该迁移';
    END IF;
END
$body$;

-- 租户策略：current_setting('app.tenant_id')，不带 missing_ok。
-- 未设置该参数时查询会失败（SQLSTATE 42704），对应安全验收 SEC-20。
CREATE OR REPLACE FUNCTION obs.apply_tenant_rls(p_table regclass)
RETURNS void
LANGUAGE plpgsql
AS $$
BEGIN
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', p_table);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', p_table);
    IF EXISTS (
        SELECT 1 FROM pg_policy
        WHERE polrelid = p_table AND polname = 'tenant_isolation'
    ) THEN
        EXECUTE format('DROP POLICY tenant_isolation ON %s', p_table);
    END IF;
    EXECUTE format(
        'CREATE POLICY tenant_isolation ON %s '
        'USING (tenant_id = current_setting(''app.tenant_id'')::bigint) '
        'WITH CHECK (tenant_id = current_setting(''app.tenant_id'')::bigint)',
        p_table
    );
END;
$$;

CREATE OR REPLACE FUNCTION obs.apply_tenant_rls_tree(p_parent regclass)
RETURNS void
LANGUAGE plpgsql
AS $$
DECLARE
    child regclass;
BEGIN
    PERFORM obs.apply_tenant_rls(p_parent);
    FOR child IN
        SELECT inhrelid::regclass
        FROM pg_inherits
        WHERE inhparent = p_parent
    LOOP
        PERFORM obs.apply_tenant_rls(child);
    END LOOP;
END;
$$;

REVOKE ALL ON FUNCTION obs.apply_tenant_rls(regclass) FROM PUBLIC;
REVOKE ALL ON FUNCTION obs.apply_tenant_rls_tree(regclass) FROM PUBLIC;

-- 度量事件。event_id 用 outbox 的 id，或前端雪花 ID。重复投递靠主键丢掉。
CREATE TABLE obs.biz_event (
    event_id        BIGINT       NOT NULL,
    tenant_id       BIGINT       NOT NULL,
    event_type      VARCHAR(64)  NOT NULL,
    source          VARCHAR(16)  NOT NULL,
    occurred_at     timestamptz  NOT NULL,
    received_at     timestamptz  NOT NULL DEFAULT now(),
    user_id         BIGINT,
    dept_id         BIGINT,
    task_id         BIGINT,
    report_id       BIGINT,
    ai_trace_id     CHAR(32),
    trace_id        CHAR(32),
    props           JSONB        NOT NULL DEFAULT '{}'::jsonb,
    PRIMARY KEY (tenant_id, event_id, occurred_at),
    CONSTRAINT chk_biz_event_source CHECK (source IN ('OUTBOX', 'FRONTEND', 'JOB')),
    -- task.blocked_changed 已定。依赖任务以后在 biz.task_dependency，本表不建。
    CONSTRAINT chk_biz_event_type CHECK (event_type IN (
        'task.created',
        'task.status_changed',
        'task.deadline_changed',
        'task.blocked_changed',
        'task.subtask.created_manually',
        'report.submitted',
        'report.reviewed',
        'ai.draft.created',
        'ai.draft.decided',
        'ai.draft.expired',
        'ui.ai_panel_opened',
        'ui.draft_viewed',
        'ui.report_form_opened',
        'ui.report_form_submitted',
        'ui.ai_result_rendered',
        'ui.simplified_mode_shown'
    ))
) PARTITION BY RANGE (occurred_at);

COMMENT ON TABLE obs.biz_event IS
    '统计服务消费 Outbox 或前端埋点后的事件。props 只放 ID 和状态、时间等必要字段，不放任务描述、日报正文、绩效数字、提示词和 Key。';
COMMENT ON COLUMN obs.biz_event.event_id IS '幂等键。Outbox 来源等于 outbox_event.id，前端来源为雪花 ID。';
COMMENT ON COLUMN obs.biz_event.props IS 'JSONB。禁止正文、提示词、Key、个人绩效原文。状态码字段见 task-state-machine.md。';
COMMENT ON COLUMN obs.biz_event.ai_trace_id IS '关联的 AI trace，32 位小写十六进制；没有 AI 参与则为空。';

-- 预建 2026-11 至 2027-02。11 月是草稿编写当月，12 月起是项目第 1 周所在月。
-- 之后按月提前建分区，到期 DETACH + DROP，不做大批量 DELETE。
CREATE TABLE obs.biz_event_2026_11 PARTITION OF obs.biz_event
    FOR VALUES FROM ('2026-11-01 00:00:00+08') TO ('2026-12-01 00:00:00+08');
CREATE TABLE obs.biz_event_2026_12 PARTITION OF obs.biz_event
    FOR VALUES FROM ('2026-12-01 00:00:00+08') TO ('2027-01-01 00:00:00+08');
CREATE TABLE obs.biz_event_2027_01 PARTITION OF obs.biz_event
    FOR VALUES FROM ('2027-01-01 00:00:00+08') TO ('2027-02-01 00:00:00+08');
CREATE TABLE obs.biz_event_2027_02 PARTITION OF obs.biz_event
    FOR VALUES FROM ('2027-02-01 00:00:00+08') TO ('2027-03-01 00:00:00+08');

CREATE INDEX idx_be_type ON obs.biz_event (tenant_id, event_type, occurred_at);
CREATE INDEX idx_be_task ON obs.biz_event (tenant_id, task_id, occurred_at) WHERE task_id IS NOT NULL;
CREATE INDEX idx_be_report ON obs.biz_event (tenant_id, report_id, occurred_at) WHERE report_id IS NOT NULL;

SELECT obs.apply_tenant_rls_tree('obs.biz_event');

GRANT USAGE ON SCHEMA obs TO tpm_app, obs_etl, obs_ops;
GRANT SELECT, INSERT ON obs.biz_event TO tpm_app, obs_etl;

DO $$
DECLARE
    child regclass;
BEGIN
    FOR child IN
        SELECT inhrelid::regclass FROM pg_inherits WHERE inhparent = 'obs.biz_event'::regclass
    LOOP
        EXECUTE format('GRANT SELECT, INSERT ON %s TO tpm_app, obs_etl', child);
    END LOOP;
END $$;
