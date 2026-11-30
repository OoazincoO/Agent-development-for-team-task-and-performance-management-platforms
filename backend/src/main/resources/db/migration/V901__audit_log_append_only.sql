-- Flyway V901
-- audit.audit_log：只追加、按租户哈希链。
-- 字段以技术设计文档第 7 章为底，并补上安全设计第 8 节要求的
-- confirmed_by、data_scope、request_id、user_agent。
-- actor_user_id = 发起人；agent_id = 执行方（委托令牌的 act / delegated，本人操作时为空）。
-- resource_type + resource_id = 资源。
-- 版本号可与架构师的迁移重排。本文件不包含口令。

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE SEQUENCE audit.audit_log_id_seq AS bigint;

CREATE TABLE audit.audit_log (
    tenant_id       BIGINT        NOT NULL,
    id              BIGINT        NOT NULL,
    actor_user_id   BIGINT,
    agent_id        TEXT,
    action          TEXT          NOT NULL,
    resource_type   TEXT,
    resource_id     TEXT,
    result          VARCHAR(16),
    detail          JSONB         NOT NULL DEFAULT '{}'::jsonb,
    ip              INET,
    trace_id        TEXT,
    request_id      TEXT,
    confirmed_by    BIGINT,
    data_scope      VARCHAR(16),
    user_agent      TEXT,
    prev_hash       TEXT          NOT NULL,
    hash            TEXT          NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT audit_log_prev_hash_hex CHECK (prev_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT audit_log_hash_hex CHECK (hash ~ '^[0-9a-f]{64}$')
);

COMMENT ON TABLE audit.audit_log IS
    '只追加审计日志。hash = sha256(prev_hash || canonical_json(除 hash 外的字段))，按 tenant_id 成链。';
COMMENT ON COLUMN audit.audit_log.actor_user_id IS '发起人（actor）。';
COMMENT ON COLUMN audit.audit_log.agent_id IS '执行方（act / delegated）。AI 代办时为智能体标识，本人直接操作时为空。';
COMMENT ON COLUMN audit.audit_log.resource_type IS '资源类型。与 resource_id 一起表示被操作的资源。';
COMMENT ON COLUMN audit.audit_log.resource_id IS '资源标识。';
COMMENT ON COLUMN audit.audit_log.confirmed_by IS 'L2 人工确认人。';
COMMENT ON COLUMN audit.audit_log.data_scope IS '操作时的数据范围：SELF、DEPT_AND_SUB、ALL、AGG。';
COMMENT ON COLUMN audit.audit_log.detail IS '参数摘要和变更前后的关键字段。不放敏感正文、口令或令牌。';
COMMENT ON COLUMN audit.audit_log.prev_hash IS '同租户上一条的 hash。链首为 64 个 0。';
COMMENT ON COLUMN audit.audit_log.hash IS '本行哈希。由触发器写入，客户端传入的值会被覆盖。';

CREATE FUNCTION audit.genesis_hash()
RETURNS text
LANGUAGE sql
IMMUTABLE
SET search_path = pg_catalog
AS $body$
    SELECT repeat('0', 64)
$body$;

CREATE FUNCTION audit.canonical_payload(
    p_tenant_id bigint,
    p_id bigint,
    p_actor_user_id bigint,
    p_agent_id text,
    p_action text,
    p_resource_type text,
    p_resource_id text,
    p_result text,
    p_detail jsonb,
    p_ip text,
    p_trace_id text,
    p_request_id text,
    p_confirmed_by bigint,
    p_data_scope text,
    p_user_agent text,
    p_prev_hash text,
    p_created_at timestamptz
)
RETURNS jsonb
LANGUAGE sql
IMMUTABLE
SET search_path = pg_catalog
AS $body$
    SELECT jsonb_build_object(
        'tenant_id', p_tenant_id,
        'id', p_id,
        'actor_user_id', p_actor_user_id,
        'agent_id', p_agent_id,
        'action', p_action,
        'resource_type', p_resource_type,
        'resource_id', p_resource_id,
        'result', p_result,
        'detail', COALESCE(p_detail, '{}'::jsonb),
        'ip', p_ip,
        'trace_id', p_trace_id,
        'request_id', p_request_id,
        'confirmed_by', p_confirmed_by,
        'data_scope', p_data_scope,
        'user_agent', p_user_agent,
        'prev_hash', p_prev_hash,
        'created_at', to_char(p_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
    )
$body$;

CREATE FUNCTION audit.row_hash(p_prev_hash text, p_payload jsonb)
RETURNS text
LANGUAGE sql
IMMUTABLE
SET search_path = pg_catalog
AS $body$
    SELECT encode(
        public.digest(
            convert_to(p_prev_hash || (p_payload::text), 'UTF8'),
            'sha256'
        ),
        'hex'
    )
$body$;

-- 所有 INSERT（含直接 INSERT）都在这里串行并覆盖 prev_hash/hash，避免绕过写入函数分叉。
CREATE FUNCTION audit.assign_hash_chain()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, audit
AS $body$
DECLARE
    v_prev text;
    v_payload jsonb;
BEGIN
    IF NEW.tenant_id IS NULL THEN
        RAISE EXCEPTION 'audit.audit_log.tenant_id is required'
            USING ERRCODE = '23502';
    END IF;

    -- 不带 missing_ok：未设置 app.tenant_id 时这里就失败，而不是静默另起一条链。
    IF current_setting('app.tenant_id')::bigint IS DISTINCT FROM NEW.tenant_id THEN
        RAISE EXCEPTION 'audit insert tenant_id does not match app.tenant_id'
            USING ERRCODE = '42501';
    END IF;

    -- 文档要求按租户 pg_advisory_xact_lock(tenant_id)，锁保持到事务结束。
    -- 必须在 nextval 之前取得锁，否则并发事务会先拿走序号再排队，链按 id 排序时会分叉。
    PERFORM pg_advisory_xact_lock(NEW.tenant_id);

    NEW.id := nextval('audit.audit_log_id_seq');
    IF NEW.created_at IS NULL THEN
        NEW.created_at := now();
    END IF;
    NEW.detail := COALESCE(NEW.detail, '{}'::jsonb);

    SELECT existing.hash
      INTO v_prev
      FROM audit.audit_log AS existing
     WHERE existing.tenant_id = NEW.tenant_id
     ORDER BY existing.id DESC
     LIMIT 1;

    IF NOT FOUND THEN
        v_prev := audit.genesis_hash();
    END IF;

    NEW.prev_hash := v_prev;
    v_payload := audit.canonical_payload(
        NEW.tenant_id,
        NEW.id,
        NEW.actor_user_id,
        NEW.agent_id,
        NEW.action,
        NEW.resource_type,
        NEW.resource_id,
        NEW.result,
        NEW.detail,
        NEW.ip::text,
        NEW.trace_id,
        NEW.request_id,
        NEW.confirmed_by,
        NEW.data_scope,
        NEW.user_agent,
        NEW.prev_hash,
        NEW.created_at
    );
    NEW.hash := audit.row_hash(NEW.prev_hash, v_payload);
    RETURN NEW;
END;
$body$;

CREATE FUNCTION audit.forbid_mutation()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog
AS $body$
BEGIN
    RAISE EXCEPTION 'audit.audit_log is append-only'
        USING ERRCODE = '42501';
END;
$body$;

CREATE TRIGGER trg_audit_assign_hash
    BEFORE INSERT ON audit.audit_log
    FOR EACH ROW
    EXECUTE FUNCTION audit.assign_hash_chain();

CREATE TRIGGER trg_audit_no_update
    BEFORE UPDATE OR DELETE ON audit.audit_log
    FOR EACH ROW
    EXECUTE FUNCTION audit.forbid_mutation();

CREATE TRIGGER trg_audit_no_truncate
    BEFORE TRUNCATE ON audit.audit_log
    FOR EACH STATEMENT
    EXECUTE FUNCTION audit.forbid_mutation();

SELECT biz.apply_tenant_rls('audit', 'audit_log');

CREATE FUNCTION audit.append_audit_log(
    p_tenant_id bigint,
    p_action text,
    p_actor_user_id bigint DEFAULT NULL,
    p_agent_id text DEFAULT NULL,
    p_resource_type text DEFAULT NULL,
    p_resource_id text DEFAULT NULL,
    p_result text DEFAULT NULL,
    p_detail jsonb DEFAULT '{}'::jsonb,
    p_ip inet DEFAULT NULL,
    p_trace_id text DEFAULT NULL,
    p_request_id text DEFAULT NULL,
    p_confirmed_by bigint DEFAULT NULL,
    p_data_scope text DEFAULT NULL,
    p_user_agent text DEFAULT NULL
)
RETURNS audit.audit_log
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, audit
AS $body$
DECLARE
    v_row audit.audit_log;
BEGIN
    IF p_tenant_id IS DISTINCT FROM current_setting('app.tenant_id')::bigint THEN
        RAISE EXCEPTION 'audit append tenant_id does not match app.tenant_id'
            USING ERRCODE = '42501';
    END IF;

    PERFORM pg_advisory_xact_lock(p_tenant_id);

    INSERT INTO audit.audit_log (
        tenant_id,
        actor_user_id,
        agent_id,
        action,
        resource_type,
        resource_id,
        result,
        detail,
        ip,
        trace_id,
        request_id,
        confirmed_by,
        data_scope,
        user_agent
    ) VALUES (
        p_tenant_id,
        p_actor_user_id,
        p_agent_id,
        p_action,
        p_resource_type,
        p_resource_id,
        p_result,
        COALESCE(p_detail, '{}'::jsonb),
        p_ip,
        p_trace_id,
        p_request_id,
        p_confirmed_by,
        p_data_scope,
        p_user_agent
    )
    RETURNING * INTO v_row;

    RETURN v_row;
END;
$body$;

-- 校验函数的所有者是执行迁移的用户（部署时应为超级用户，或单独的 BYPASSRLS 迁移角色）。
-- 应用四个角色保持 NOBYPASSRLS，且只有 audit_owner 可以执行本函数。
-- 若所有者不能绕过 RLS，函数直接失败，避免只校验到当前租户却报告整链完好。
CREATE FUNCTION audit.verify_hash_chain(p_tenant_id bigint DEFAULT NULL)
RETURNS TABLE (
    tenant_id bigint,
    checked_rows bigint,
    ok boolean,
    broken_at_id bigint,
    reason text
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, audit
AS $body$
DECLARE
    v_owner_bypass boolean;
    v_tenant bigint;
    v_prev text;
    v_row record;
    v_count bigint;
    v_expected text;
    v_reason text;
    v_broken bigint;
    v_ok boolean;
    v_seen boolean := false;
BEGIN
    SELECT r.rolsuper OR r.rolbypassrls
      INTO v_owner_bypass
      FROM pg_roles AS r
     WHERE r.rolname = current_user;

    IF NOT COALESCE(v_owner_bypass, false) THEN
        RAISE EXCEPTION 'audit.verify_hash_chain owner must be superuser or BYPASSRLS'
            USING ERRCODE = '42501';
    END IF;

    FOR v_tenant IN
        SELECT DISTINCT existing.tenant_id
          FROM audit.audit_log AS existing
         WHERE p_tenant_id IS NULL OR existing.tenant_id = p_tenant_id
         ORDER BY 1
    LOOP
        v_seen := true;
        v_prev := audit.genesis_hash();
        v_count := 0;
        v_ok := true;
        v_broken := NULL;
        v_reason := NULL;

        FOR v_row IN
            SELECT *
              FROM audit.audit_log AS existing
             WHERE existing.tenant_id = v_tenant
             ORDER BY existing.id
        LOOP
            v_count := v_count + 1;
            IF v_row.prev_hash IS DISTINCT FROM v_prev THEN
                v_ok := false;
                v_broken := v_row.id;
                v_reason := 'prev_hash mismatch (fork or gap)';
                EXIT;
            END IF;

            v_expected := audit.row_hash(
                v_row.prev_hash,
                audit.canonical_payload(
                    v_row.tenant_id,
                    v_row.id,
                    v_row.actor_user_id,
                    v_row.agent_id,
                    v_row.action,
                    v_row.resource_type,
                    v_row.resource_id,
                    v_row.result,
                    v_row.detail,
                    v_row.ip::text,
                    v_row.trace_id,
                    v_row.request_id,
                    v_row.confirmed_by,
                    v_row.data_scope,
                    v_row.user_agent,
                    v_row.prev_hash,
                    v_row.created_at
                )
            );

            IF v_row.hash IS DISTINCT FROM v_expected THEN
                v_ok := false;
                v_broken := v_row.id;
                v_reason := 'hash mismatch (row tampered)';
                EXIT;
            END IF;

            v_prev := v_row.hash;
        END LOOP;

        tenant_id := v_tenant;
        checked_rows := v_count;
        ok := v_ok;
        broken_at_id := v_broken;
        reason := v_reason;
        RETURN NEXT;
    END LOOP;

    IF p_tenant_id IS NOT NULL AND NOT v_seen THEN
        tenant_id := p_tenant_id;
        checked_rows := 0;
        ok := true;
        broken_at_id := NULL;
        reason := NULL;
        RETURN NEXT;
    END IF;
END;
$body$;

ALTER TABLE audit.audit_log OWNER TO audit_owner;
ALTER SEQUENCE audit.audit_log_id_seq OWNER TO audit_owner;
ALTER FUNCTION audit.assign_hash_chain() OWNER TO audit_owner;
ALTER FUNCTION audit.append_audit_log(
    bigint, text, bigint, text, text, text, text, jsonb, inet, text, text, bigint, text, text
) OWNER TO audit_owner;

REVOKE ALL ON TABLE audit.audit_log FROM PUBLIC;
REVOKE UPDATE, DELETE, TRUNCATE ON TABLE audit.audit_log FROM PUBLIC, app_rw, ai_ro, obs_ops;
GRANT INSERT, SELECT ON TABLE audit.audit_log TO app_rw;
GRANT INSERT ON TABLE audit.audit_log TO obs_ops;
GRANT SELECT ON TABLE audit.audit_log TO audit_owner;

REVOKE ALL ON FUNCTION audit.genesis_hash() FROM PUBLIC;
REVOKE ALL ON FUNCTION audit.canonical_payload(
    bigint, bigint, bigint, text, text, text, text, text, jsonb, text, text, text, bigint, text, text, text, timestamptz
) FROM PUBLIC;
REVOKE ALL ON FUNCTION audit.row_hash(text, jsonb) FROM PUBLIC;
REVOKE ALL ON FUNCTION audit.assign_hash_chain() FROM PUBLIC;
REVOKE ALL ON FUNCTION audit.forbid_mutation() FROM PUBLIC;
REVOKE ALL ON FUNCTION audit.append_audit_log(
    bigint, text, bigint, text, text, text, text, jsonb, inet, text, text, bigint, text, text
) FROM PUBLIC;
REVOKE ALL ON FUNCTION audit.verify_hash_chain(bigint) FROM PUBLIC;

GRANT EXECUTE ON FUNCTION audit.genesis_hash() TO audit_owner;
GRANT EXECUTE ON FUNCTION audit.canonical_payload(
    bigint, bigint, bigint, text, text, text, text, text, jsonb, text, text, text, bigint, text, text, text, timestamptz
) TO audit_owner;
GRANT EXECUTE ON FUNCTION audit.row_hash(text, jsonb) TO audit_owner;
GRANT EXECUTE ON FUNCTION audit.assign_hash_chain() TO app_rw, obs_ops, audit_owner;
GRANT EXECUTE ON FUNCTION audit.forbid_mutation() TO app_rw, ai_ro, obs_ops, audit_owner;
GRANT EXECUTE ON FUNCTION audit.append_audit_log(
    bigint, text, bigint, text, text, text, text, jsonb, inet, text, text, bigint, text, text
) TO app_rw, obs_ops;
GRANT EXECUTE ON FUNCTION audit.verify_hash_chain(bigint) TO audit_owner;
