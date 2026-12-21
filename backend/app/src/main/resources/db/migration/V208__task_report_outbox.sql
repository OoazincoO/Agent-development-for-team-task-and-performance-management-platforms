-- 任务、改期、日报与 Outbox。版本从 V208 起，避开已占用的 V1、V200–V206，以及打开中的 PR #16 的 V207。
-- 不修改任何已合并迁移，也不打开 Flyway outOfOrder。
-- 列名对齐 V202 统计引用：biz.task_transition.changed_at / to_status=PENDING_ACCEPT，
-- biz.task_due_change.resets_baseline。状态码只用 TODO / IN_PROGRESS / PENDING_ACCEPT / DONE / CLOSED。
-- 所有带 tenant_id 的新表 ENABLE + FORCE RLS，策略 tenant_isolation，current_setting 不带 missing_ok。

CREATE TABLE biz.task (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    parent_id BIGINT,
    title VARCHAR(200) NOT NULL,
    description TEXT,
    status VARCHAR(16) NOT NULL,
    priority VARCHAR(4) NOT NULL,
    assignee_id BIGINT NOT NULL,
    dept_id BIGINT NOT NULL,
    creator_id BIGINT NOT NULL,
    due_date DATE NOT NULL,
    baseline_due_date DATE,
    estimate_hours NUMERIC(6,1),
    blocked BOOLEAN NOT NULL DEFAULT false,
    blocked_reason TEXT,
    close_reason VARCHAR(16),
    rework_count INT NOT NULL DEFAULT 0,
    is_leaf BOOLEAN NOT NULL DEFAULT true,
    is_backfill BOOLEAN NOT NULL DEFAULT false,
    source VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
    ai_draft_id BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    first_in_progress_at TIMESTAMPTZ,
    last_submitted_at TIMESTAMPTZ,
    accepted_submitted_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    closed_at TIMESTAMPTZ,
    version INT NOT NULL DEFAULT 0,
    deleted BOOLEAN NOT NULL DEFAULT false,
    search_tsv TSVECTOR,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT task_status_chk CHECK (status IN ('TODO', 'IN_PROGRESS', 'PENDING_ACCEPT', 'DONE', 'CLOSED')),
    CONSTRAINT task_priority_chk CHECK (priority IN ('P0', 'P1', 'P2', 'P3')),
    CONSTRAINT task_close_reason_chk CHECK (
        close_reason IS NULL OR close_reason IN ('CANCELLED', 'DUPLICATE', 'INVALID', 'MERGED', 'ABANDONED')
    ),
    CONSTRAINT task_source_chk CHECK (source IN ('MANUAL', 'AI_DRAFT')),
    CONSTRAINT task_title_len CHECK (char_length(title) BETWEEN 1 AND 200),
    CONSTRAINT task_rework_chk CHECK (rework_count >= 0),
    CONSTRAINT task_version_chk CHECK (version >= 0),
    CONSTRAINT task_parent_fk FOREIGN KEY (tenant_id, parent_id) REFERENCES biz.task (tenant_id, id),
    CONSTRAINT task_assignee_fk FOREIGN KEY (tenant_id, assignee_id) REFERENCES biz.sys_user (tenant_id, id),
    CONSTRAINT task_creator_fk FOREIGN KEY (tenant_id, creator_id) REFERENCES biz.sys_user (tenant_id, id),
    CONSTRAINT task_dept_fk FOREIGN KEY (tenant_id, dept_id) REFERENCES biz.org_dept (tenant_id, id)
);

CREATE INDEX idx_task_board ON biz.task (tenant_id, dept_id, status) WHERE deleted = false;
CREATE INDEX idx_task_assignee ON biz.task (tenant_id, assignee_id, status) WHERE deleted = false;
CREATE INDEX idx_task_due ON biz.task (tenant_id, due_date)
    WHERE deleted = false AND status IN ('TODO', 'IN_PROGRESS', 'PENDING_ACCEPT');
CREATE INDEX idx_task_parent ON biz.task (tenant_id, parent_id) WHERE deleted = false AND parent_id IS NOT NULL;
CREATE INDEX idx_task_tsv ON biz.task USING GIN (search_tsv);

CREATE TABLE biz.task_participant (
    tenant_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, task_id, user_id),
    CONSTRAINT task_participant_task_fk FOREIGN KEY (tenant_id, task_id) REFERENCES biz.task (tenant_id, id),
    CONSTRAINT task_participant_user_fk FOREIGN KEY (tenant_id, user_id) REFERENCES biz.sys_user (tenant_id, id)
);

CREATE TABLE biz.task_dependency (
    tenant_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    depends_on_task_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, task_id, depends_on_task_id),
    CONSTRAINT task_dependency_self_chk CHECK (task_id <> depends_on_task_id),
    CONSTRAINT task_dependency_task_fk FOREIGN KEY (tenant_id, task_id) REFERENCES biz.task (tenant_id, id),
    CONSTRAINT task_dependency_dep_fk FOREIGN KEY (tenant_id, depends_on_task_id) REFERENCES biz.task (tenant_id, id)
);

CREATE TABLE biz.task_transition (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    from_status VARCHAR(16),
    to_status VARCHAR(16) NOT NULL,
    action VARCHAR(32) NOT NULL,
    operator_id BIGINT NOT NULL,
    agent_id TEXT,
    reason TEXT,
    close_reason VARCHAR(16),
    assignee_id BIGINT NOT NULL,
    dept_id BIGINT NOT NULL,
    trace_id TEXT,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT task_transition_to_chk CHECK (to_status IN ('TODO', 'IN_PROGRESS', 'PENDING_ACCEPT', 'DONE', 'CLOSED')),
    CONSTRAINT task_transition_from_chk CHECK (
        from_status IS NULL OR from_status IN ('TODO', 'IN_PROGRESS', 'PENDING_ACCEPT', 'DONE', 'CLOSED')
    ),
    CONSTRAINT task_transition_close_chk CHECK (
        close_reason IS NULL OR close_reason IN ('CANCELLED', 'DUPLICATE', 'INVALID', 'MERGED', 'ABANDONED')
    ),
    CONSTRAINT task_transition_task_fk FOREIGN KEY (tenant_id, task_id) REFERENCES biz.task (tenant_id, id)
);

CREATE INDEX idx_task_transition_task ON biz.task_transition (tenant_id, task_id, changed_at);
CREATE INDEX idx_task_transition_dept ON biz.task_transition (tenant_id, dept_id, changed_at);

CREATE TABLE biz.task_due_change (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    old_due_date DATE NOT NULL,
    new_due_date DATE NOT NULL,
    reason_type VARCHAR(24) NOT NULL,
    reason TEXT,
    applicant_id BIGINT NOT NULL,
    approver_id BIGINT,
    status VARCHAR(16) NOT NULL,
    resets_baseline BOOLEAN NOT NULL DEFAULT false,
    decided_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    trace_id TEXT,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT task_due_change_reason_chk CHECK (
        reason_type IN ('REQUIREMENT_CHANGE', 'DELAY', 'DEPENDENCY_BLOCKED', 'UNDERESTIMATED', 'OTHER')
    ),
    CONSTRAINT task_due_change_status_chk CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'APPLIED')),
    CONSTRAINT task_due_change_task_fk FOREIGN KEY (tenant_id, task_id) REFERENCES biz.task (tenant_id, id)
);

CREATE INDEX idx_task_due_change_task ON biz.task_due_change (tenant_id, task_id, created_at);

CREATE TABLE biz.daily_report (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    dept_id BIGINT NOT NULL,
    report_date DATE NOT NULL,
    status VARCHAR(16) NOT NULL,
    problems TEXT,
    tomorrow_plan TEXT,
    is_late BOOLEAN NOT NULL DEFAULT false,
    submitted_at TIMESTAMPTZ,
    reviewed_at TIMESTAMPTZ,
    reviewer_id BIGINT,
    review_comment TEXT,
    return_reason TEXT,
    source VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
    ai_draft_id BIGINT,
    version INT NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT daily_report_uk UNIQUE (tenant_id, user_id, report_date),
    CONSTRAINT daily_report_status_chk CHECK (status IN ('DRAFT', 'SUBMITTED', 'RETURNED')),
    CONSTRAINT daily_report_source_chk CHECK (source IN ('MANUAL', 'AI_DRAFT')),
    CONSTRAINT daily_report_user_fk FOREIGN KEY (tenant_id, user_id) REFERENCES biz.sys_user (tenant_id, id),
    CONSTRAINT daily_report_dept_fk FOREIGN KEY (tenant_id, dept_id) REFERENCES biz.org_dept (tenant_id, id)
);

CREATE TABLE biz.daily_report_item (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    report_id BIGINT NOT NULL,
    task_id BIGINT,
    content TEXT NOT NULL,
    hours NUMERIC(4,1) NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT daily_report_item_hours_chk CHECK (hours > 0 AND hours * 2 = trunc(hours * 2)),
    CONSTRAINT daily_report_item_report_fk FOREIGN KEY (tenant_id, report_id) REFERENCES biz.daily_report (tenant_id, id)
);

CREATE INDEX idx_daily_report_item_report ON biz.daily_report_item (tenant_id, report_id);

CREATE TABLE biz.outbox_event (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_id BIGINT NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    event_version SMALLINT NOT NULL DEFAULT 1,
    payload JSONB NOT NULL,
    traceparent VARCHAR(55),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    attempts INT NOT NULL DEFAULT 0,
    last_error VARCHAR(500),
    PRIMARY KEY (tenant_id, id)
);

CREATE INDEX idx_outbox_unpub ON biz.outbox_event (created_at) WHERE published_at IS NULL;

ALTER TABLE biz.task OWNER TO app_owner;
ALTER TABLE biz.task_participant OWNER TO app_owner;
ALTER TABLE biz.task_dependency OWNER TO app_owner;
ALTER TABLE biz.task_transition OWNER TO app_owner;
ALTER TABLE biz.task_due_change OWNER TO app_owner;
ALTER TABLE biz.daily_report OWNER TO app_owner;
ALTER TABLE biz.daily_report_item OWNER TO app_owner;
ALTER TABLE biz.outbox_event OWNER TO app_owner;

DO $$
DECLARE
    rel text;
BEGIN
    FOREACH rel IN ARRAY ARRAY[
        'biz.task',
        'biz.task_participant',
        'biz.task_dependency',
        'biz.task_transition',
        'biz.task_due_change',
        'biz.daily_report',
        'biz.daily_report_item',
        'biz.outbox_event'
    ]
    LOOP
        EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', rel);
        EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', rel);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON %s', rel);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %s '
            || 'USING (tenant_id = current_setting(''app.tenant_id'')::bigint) '
            || 'WITH CHECK (tenant_id = current_setting(''app.tenant_id'')::bigint)',
            rel
        );
    END LOOP;
END $$;

REVOKE ALL ON TABLE biz.task, biz.task_participant, biz.task_dependency, biz.task_transition,
    biz.task_due_change, biz.daily_report, biz.daily_report_item, biz.outbox_event FROM PUBLIC;

GRANT SELECT, INSERT, UPDATE ON TABLE biz.task TO app_rw;
GRANT SELECT, INSERT, DELETE ON TABLE biz.task_participant TO app_rw;
GRANT SELECT, INSERT, DELETE ON TABLE biz.task_dependency TO app_rw;
GRANT SELECT, INSERT ON TABLE biz.task_transition TO app_rw;
GRANT SELECT, INSERT, UPDATE ON TABLE biz.task_due_change TO app_rw;
GRANT SELECT, INSERT, UPDATE ON TABLE biz.daily_report TO app_rw;
GRANT SELECT, INSERT, DELETE ON TABLE biz.daily_report_item TO app_rw;
GRANT SELECT, INSERT, UPDATE ON TABLE biz.outbox_event TO app_rw;

-- 后台中继需要枚举租户后再逐个 SET LOCAL。函数只返回租户 ID，属主沿用已有的 auth_definer
-- （NOLOGIN、BYPASSRLS），应用角色仍然 NOBYPASSRLS。
CREATE FUNCTION biz.list_tenant_ids()
RETURNS TABLE (tenant_id bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = biz, pg_temp
AS $$
    SELECT id FROM biz.tenant WHERE status = 1 ORDER BY id
$$;

ALTER FUNCTION biz.list_tenant_ids() OWNER TO auth_definer;
REVOKE ALL ON FUNCTION biz.list_tenant_ids() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION biz.list_tenant_ids() TO app_rw;

INSERT INTO biz.role_permission (tenant_id, role_code, permission)
SELECT t.id, g.role_code, g.permission
FROM biz.tenant t
CROSS JOIN (
    VALUES
        ('EMPLOYEE', 'task:read'),
        ('EMPLOYEE', 'task:write'),
        ('EMPLOYEE', 'report:read'),
        ('EMPLOYEE', 'report:write'),
        ('DEPT_LEADER', 'task:read'),
        ('DEPT_LEADER', 'task:write'),
        ('DEPT_LEADER', 'task:accept'),
        ('DEPT_LEADER', 'task:close'),
        ('DEPT_LEADER', 'task:due-approve'),
        ('DEPT_LEADER', 'report:read'),
        ('DEPT_LEADER', 'report:write'),
        ('DEPT_LEADER', 'report:review'),
        ('SUPER_ADMIN', 'task:read'),
        ('SUPER_ADMIN', 'task:write'),
        ('SUPER_ADMIN', 'task:accept'),
        ('SUPER_ADMIN', 'task:close'),
        ('SUPER_ADMIN', 'task:due-approve'),
        ('SUPER_ADMIN', 'report:read'),
        ('SUPER_ADMIN', 'report:write'),
        ('SUPER_ADMIN', 'report:review')
) AS g(role_code, permission)
ON CONFLICT DO NOTHING;
