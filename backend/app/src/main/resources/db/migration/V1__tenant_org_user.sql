-- 账号、组织、多租户底座。
-- 运行时连接是 app_rw：NOSUPERUSER、NOBYPASSRLS、NOINHERIT，且不是表所有者。
-- 表所有者 app_owner 同样 NOBYPASSRLS；FORCE ROW LEVEL SECURITY 让所有者也受策略约束。
-- 登录时尚无 JWT，不能从令牌取租户。仅 auth_definer（NOLOGIN + BYPASSRLS）名下的
-- SECURITY DEFINER 函数可以按租户编码定位账号。应用角色不能继承这两个角色。
-- current_setting('app.tenant_id') 不带 missing_ok：未 SET LOCAL 时查询直接失败。

CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS vector;

CREATE SCHEMA IF NOT EXISTS biz;
CREATE SCHEMA IF NOT EXISTS audit;

REVOKE ALL ON SCHEMA biz FROM PUBLIC;
REVOKE ALL ON SCHEMA audit FROM PUBLIC;
GRANT USAGE ON SCHEMA biz TO app_rw, auth_definer, app_owner;
GRANT USAGE ON SCHEMA audit TO app_rw, app_owner;
-- 外键检查以表所有者 app_owner 的身份执行，因此所有者也必须能 USAGE 这些 schema。

CREATE TABLE biz.tenant (
    id BIGINT PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    status SMALLINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT tenant_self CHECK (tenant_id = id),
    CONSTRAINT tenant_status_chk CHECK (status IN (1, 2)),
    CONSTRAINT tenant_code_fmt CHECK (code ~ '^[a-z0-9][a-z0-9-]{1,62}$'),
    CONSTRAINT tenant_name_len CHECK (char_length(name) BETWEEN 1 AND 100),
    CONSTRAINT tenant_code_uk UNIQUE (tenant_id, code),
    CONSTRAINT tenant_code_global_uk UNIQUE (code)
);

CREATE TABLE biz.org_dept (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    parent_id BIGINT,
    name TEXT NOT NULL,
    leader_id BIGINT,
    deputy_leader_id BIGINT,
    deleted BOOLEAN NOT NULL DEFAULT false,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT org_dept_name_len CHECK (char_length(name) BETWEEN 1 AND 100),
    CONSTRAINT org_dept_parent_fk FOREIGN KEY (tenant_id, parent_id) REFERENCES biz.org_dept (tenant_id, id)
);

CREATE TABLE biz.org_dept_closure (
    tenant_id BIGINT NOT NULL,
    ancestor_id BIGINT NOT NULL,
    descendant_id BIGINT NOT NULL,
    depth INT NOT NULL,
    PRIMARY KEY (tenant_id, ancestor_id, descendant_id),
    CONSTRAINT org_dept_closure_depth_chk CHECK (depth >= 0),
    CONSTRAINT org_dept_closure_anc_fk FOREIGN KEY (tenant_id, ancestor_id) REFERENCES biz.org_dept (tenant_id, id),
    CONSTRAINT org_dept_closure_desc_fk FOREIGN KEY (tenant_id, descendant_id) REFERENCES biz.org_dept (tenant_id, id)
);

CREATE INDEX idx_org_dept_closure_desc ON biz.org_dept_closure (tenant_id, descendant_id);

CREATE TABLE biz.sys_user (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    email_hmac BYTEA NOT NULL,
    email_enc BYTEA NOT NULL,
    phone_enc BYTEA,
    name TEXT NOT NULL,
    password_hash TEXT NOT NULL,
    dept_id BIGINT NOT NULL,
    status SMALLINT NOT NULL,
    scope_ver INT NOT NULL DEFAULT 1,
    totp_enabled BOOLEAN NOT NULL DEFAULT false,
    totp_secret_enc BYTEA,
    platform_admin BOOLEAN NOT NULL DEFAULT false,
    joined_at DATE,
    left_at DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT sys_user_email_uk UNIQUE (tenant_id, email_hmac),
    CONSTRAINT sys_user_status_chk CHECK (status IN (1, 2)),
    CONSTRAINT sys_user_name_len CHECK (char_length(name) BETWEEN 1 AND 100),
    CONSTRAINT sys_user_scope_ver_chk CHECK (scope_ver >= 1),
    CONSTRAINT sys_user_totp_chk CHECK ((NOT totp_enabled) OR totp_secret_enc IS NOT NULL),
    CONSTRAINT sys_user_dept_fk FOREIGN KEY (tenant_id, dept_id) REFERENCES biz.org_dept (tenant_id, id)
);

CREATE INDEX idx_sys_user_dept ON biz.sys_user (tenant_id, dept_id);

CREATE TABLE biz.user_role (
    tenant_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    role_code TEXT NOT NULL,
    PRIMARY KEY (tenant_id, user_id, role_code),
    CONSTRAINT user_role_code_chk CHECK (role_code IN ('SUPER_ADMIN', 'DEPT_LEADER', 'EMPLOYEE')),
    CONSTRAINT user_role_user_fk FOREIGN KEY (tenant_id, user_id) REFERENCES biz.sys_user (tenant_id, id)
);

CREATE TABLE biz.role_permission (
    tenant_id BIGINT NOT NULL,
    role_code TEXT NOT NULL,
    permission TEXT NOT NULL,
    PRIMARY KEY (tenant_id, role_code, permission),
    CONSTRAINT role_permission_code_chk CHECK (role_code IN ('SUPER_ADMIN', 'DEPT_LEADER', 'EMPLOYEE')),
    CONSTRAINT role_permission_fmt CHECK (permission ~ '^[a-z][a-z0-9:_-]{1,64}$')
);

CREATE TABLE audit.audit_log (
    tenant_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    actor_user_id BIGINT,
    agent_id TEXT,
    action TEXT NOT NULL,
    resource_type TEXT,
    resource_id TEXT,
    result VARCHAR(16) NOT NULL,
    detail JSONB,
    ip INET,
    trace_id TEXT,
    prev_hash TEXT,
    hash TEXT NOT NULL,
    confirmed_by BIGINT,
    data_scope TEXT,
    request_id TEXT,
    user_agent TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT audit_result_chk CHECK (result IN ('SUCCESS', 'DENIED', 'FAILURE'))
);

CREATE INDEX idx_audit_log_tail ON audit.audit_log (tenant_id, created_at DESC, id DESC);

ALTER TABLE biz.tenant OWNER TO app_owner;
ALTER TABLE biz.org_dept OWNER TO app_owner;
ALTER TABLE biz.org_dept_closure OWNER TO app_owner;
ALTER TABLE biz.sys_user OWNER TO app_owner;
ALTER TABLE biz.user_role OWNER TO app_owner;
ALTER TABLE biz.role_permission OWNER TO app_owner;
ALTER TABLE audit.audit_log OWNER TO app_owner;

DO $$
DECLARE
    rel text;
BEGIN
    FOREACH rel IN ARRAY ARRAY[
        'biz.tenant',
        'biz.org_dept',
        'biz.org_dept_closure',
        'biz.sys_user',
        'biz.user_role',
        'biz.role_permission',
        'audit.audit_log'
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

GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA biz TO app_rw;
GRANT SELECT ON TABLE biz.tenant, biz.sys_user TO auth_definer;

REVOKE ALL ON TABLE audit.audit_log FROM PUBLIC;
GRANT SELECT, INSERT ON TABLE audit.audit_log TO app_rw;
REVOKE UPDATE, DELETE, TRUNCATE ON TABLE audit.audit_log FROM app_rw;

CREATE FUNCTION biz.lookup_tenant_id(p_code text)
RETURNS bigint
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = biz, pg_temp
AS $$
    SELECT id FROM biz.tenant WHERE code = p_code
$$;

CREATE FUNCTION biz.resolve_login(p_tenant_code text, p_email_hmac bytea)
RETURNS TABLE (
    tenant_id bigint,
    user_id bigint,
    password_hash text,
    status smallint,
    totp_enabled boolean,
    totp_secret_enc bytea
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = biz, pg_temp
AS $$
    SELECT u.tenant_id, u.id, u.password_hash, u.status, u.totp_enabled, u.totp_secret_enc
    FROM biz.sys_user u
    JOIN biz.tenant t ON t.id = u.tenant_id
    WHERE t.code = p_tenant_code
      AND t.status = 1
      AND u.email_hmac = p_email_hmac
$$;

ALTER FUNCTION biz.lookup_tenant_id(text) OWNER TO auth_definer;
ALTER FUNCTION biz.resolve_login(text, bytea) OWNER TO auth_definer;

REVOKE ALL ON FUNCTION biz.lookup_tenant_id(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION biz.resolve_login(text, bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION biz.lookup_tenant_id(text) TO app_rw;
GRANT EXECUTE ON FUNCTION biz.resolve_login(text, bytea) TO app_rw;
