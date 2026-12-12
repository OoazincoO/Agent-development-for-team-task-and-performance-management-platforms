-- 依赖 PR #7 的 V1__tenant_org_user.sql 先执行。
-- 不重复创建 app_rw / app_owner / auth_definer，也不重建 audit.audit_log 或业务表。
-- #7 的审计表已经有 confirmed_by、data_scope、request_id、user_agent、prev_hash、hash，这里不 ADD COLUMN。
-- 版本放在 V200，避开底座 V1–V99 和指标表 V100–V103。合并前必须先合入 #7。
-- RLS 沿用 V1 的 tenant_isolation（ENABLE + FORCE，current_setting 不带 missing_ok），不再另写一套策略。

CREATE ROLE ai_ro
    NOLOGIN
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE
    NOREPLICATION
    NOBYPASSRLS
    NOINHERIT;

CREATE ROLE obs_ops
    NOLOGIN
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE
    NOREPLICATION
    NOBYPASSRLS
    NOINHERIT;

CREATE ROLE audit_owner
    NOLOGIN
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE
    NOREPLICATION
    NOBYPASSRLS
    NOINHERIT;

COMMENT ON ROLE ai_ro IS
    'AI 服务组角色。NOLOGIN、NOBYPASSRLS。对 biz 只读。';
COMMENT ON ROLE obs_ops IS
    '运维组角色。NOLOGIN、NOBYPASSRLS。审计表只有经函数的 INSERT。';
COMMENT ON ROLE audit_owner IS
    'audit.audit_log 的所有者。不作为应用连接角色，口令不写进迁移。';

GRANT USAGE ON SCHEMA biz TO ai_ro;
GRANT USAGE ON SCHEMA audit TO obs_ops, audit_owner;
GRANT SELECT ON ALL TABLES IN SCHEMA biz TO ai_ro;
ALTER DEFAULT PRIVILEGES IN SCHEMA biz GRANT SELECT ON TABLES TO ai_ro;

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

-- 直接 INSERT（含底座 AuditService）也会走这个触发器。
-- 不改调用方传入的 id：底座用雪花算法自行分配。
-- 按 created_at、id 取链尾，与 V1 的 idx_audit_log_tail 一致。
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
    IF NEW.tenant_id IS NULL OR NEW.id IS NULL THEN
        RAISE EXCEPTION 'audit.audit_log.tenant_id and id are required'
            USING ERRCODE = '23502';
    END IF;

    IF current_setting('app.tenant_id')::bigint IS DISTINCT FROM NEW.tenant_id THEN
        RAISE EXCEPTION 'audit insert tenant_id does not match app.tenant_id'
            USING ERRCODE = '42501';
    END IF;

    PERFORM pg_advisory_xact_lock(NEW.tenant_id);

    IF NEW.created_at IS NULL THEN
        NEW.created_at := clock_timestamp();
    END IF;
    NEW.detail := COALESCE(NEW.detail, '{}'::jsonb);

    -- 链尾是还没有后继的那一行。不能按事务开始时的 created_at 排序，
    -- 否则后拿到锁的事务可能带着更早的时间戳插到链头前面。
    SELECT existing.hash
      INTO v_prev
      FROM audit.audit_log AS existing
     WHERE existing.tenant_id = NEW.tenant_id
       AND NOT EXISTS (
            SELECT 1
              FROM audit.audit_log AS child
             WHERE child.tenant_id = existing.tenant_id
               AND child.prev_hash = existing.hash
       )
     ORDER BY existing.created_at DESC, existing.id DESC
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

CREATE FUNCTION audit.append_audit_log(
    p_tenant_id bigint,
    p_id bigint,
    p_action text,
    p_result text,
    p_actor_user_id bigint DEFAULT NULL,
    p_agent_id text DEFAULT NULL,
    p_resource_type text DEFAULT NULL,
    p_resource_id text DEFAULT NULL,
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
        id,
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
        p_id,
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

-- 所有者必须能读全部租户的链。应用角色保持 NOBYPASSRLS，不能执行本函数。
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
    v_expected_count bigint;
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

        LOOP
            SELECT count(*)
              INTO v_expected_count
              FROM audit.audit_log AS existing
             WHERE existing.tenant_id = v_tenant
               AND existing.prev_hash = v_prev;

            IF v_expected_count > 1 THEN
                v_ok := false;
                v_reason := 'prev_hash mismatch (fork or gap)';
                SELECT existing.id
                  INTO v_broken
                  FROM audit.audit_log AS existing
                 WHERE existing.tenant_id = v_tenant
                   AND existing.prev_hash = v_prev
                 ORDER BY existing.id
                 LIMIT 1;
                EXIT;
            END IF;

            EXIT WHEN v_expected_count = 0;

            SELECT *
              INTO v_row
              FROM audit.audit_log AS existing
             WHERE existing.tenant_id = v_tenant
               AND existing.prev_hash = v_prev;

            v_count := v_count + 1;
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
            IF v_count > 1000000 THEN
                v_ok := false;
                v_broken := v_row.id;
                v_reason := 'prev_hash mismatch (fork or gap)';
                EXIT;
            END IF;
        END LOOP;

        IF v_ok AND v_count <> (
            SELECT count(*) FROM audit.audit_log AS existing WHERE existing.tenant_id = v_tenant
        ) THEN
            v_ok := false;
            v_reason := 'prev_hash mismatch (fork or gap)';
            SELECT existing.id
              INTO v_broken
              FROM audit.audit_log AS existing
             WHERE existing.tenant_id = v_tenant
               AND existing.prev_hash IS DISTINCT FROM audit.genesis_hash()
               AND NOT EXISTS (
                    SELECT 1
                      FROM audit.audit_log AS parent
                     WHERE parent.tenant_id = existing.tenant_id
                       AND parent.hash = existing.prev_hash
               )
             ORDER BY existing.id
             LIMIT 1;
        END IF;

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
ALTER FUNCTION audit.assign_hash_chain() OWNER TO audit_owner;
ALTER FUNCTION audit.append_audit_log(
    bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
) OWNER TO audit_owner;

REVOKE UPDATE, DELETE, TRUNCATE ON TABLE audit.audit_log FROM PUBLIC, app_rw, ai_ro, obs_ops;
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
    bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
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
    bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
) TO app_rw, obs_ops;
GRANT EXECUTE ON FUNCTION audit.verify_hash_chain(bigint) TO audit_owner;
