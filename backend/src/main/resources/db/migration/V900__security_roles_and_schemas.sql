-- Flyway V900
-- 安全基线：数据库角色、schema，以及可复用的租户 RLS 模板。
-- 版本号从 V900 起，避免与正在并行初始化的业务迁移撞号。
-- 合并主干前可以与架构师重排版本号。本文件不包含口令或登录用户。

CREATE ROLE app_rw
    NOLOGIN
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE
    NOREPLICATION
    NOBYPASSRLS;

CREATE ROLE ai_ro
    NOLOGIN
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE
    NOREPLICATION
    NOBYPASSRLS;

CREATE ROLE obs_ops
    NOLOGIN
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE
    NOREPLICATION
    NOBYPASSRLS;

CREATE ROLE audit_owner
    NOLOGIN
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE
    NOREPLICATION
    NOBYPASSRLS;

COMMENT ON ROLE app_rw IS
    '业务读写组角色。NOLOGIN、NOBYPASSRLS。部署时另建登录用户并 GRANT app_rw TO 该用户；口令只放在密钥管理中。';
COMMENT ON ROLE ai_ro IS
    'AI 服务组角色。对 biz 只读，不能写业务表，也不能执行模型生成的 SQL。';
COMMENT ON ROLE obs_ops IS
    '运维组角色。NOBYPASSRLS。默认不授权业务表；审计表只有 INSERT。';
COMMENT ON ROLE audit_owner IS
    'audit.audit_log 的所有者。不作为应用连接角色。凭据只在密钥管理中，不写入迁移。';

CREATE SCHEMA biz;
CREATE SCHEMA audit;

REVOKE ALL ON SCHEMA biz FROM PUBLIC;
REVOKE ALL ON SCHEMA audit FROM PUBLIC;

GRANT USAGE ON SCHEMA biz TO app_rw, ai_ro;
GRANT USAGE ON SCHEMA audit TO app_rw, obs_ops, audit_owner;

-- 同一迁移用户之后创建的 biz 表会自动得到这些权限。
-- 若架构师的 Flyway 用户不是执行本脚本的角色，需要用那个用户重放这两句。
-- 默认权限不会开启 RLS；每张含 tenant_id 的新表仍要调用 biz.apply_tenant_rls。
ALTER DEFAULT PRIVILEGES IN SCHEMA biz
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO app_rw;
ALTER DEFAULT PRIVILEGES IN SCHEMA biz
    GRANT SELECT ON TABLES TO ai_ro;

-- 可复用模板。建表后执行：
--   SELECT biz.apply_tenant_rls('biz', 'your_table');
-- 表必须有 tenant_id 列。策略不带 missing_ok，未 SET app.tenant_id 时语句报错（42704）。
CREATE FUNCTION biz.apply_tenant_rls(p_schema text, p_table text)
RETURNS void
LANGUAGE plpgsql
AS $body$
BEGIN
    IF p_schema !~ '^[A-Za-z_][A-Za-z0-9_]*$'
       OR p_table !~ '^[A-Za-z_][A-Za-z0-9_]*$' THEN
        RAISE EXCEPTION 'apply_tenant_rls: schema and table must be plain identifiers'
            USING ERRCODE = '42602';
    END IF;

    EXECUTE format('ALTER TABLE %I.%I ENABLE ROW LEVEL SECURITY', p_schema, p_table);
    EXECUTE format('ALTER TABLE %I.%I FORCE ROW LEVEL SECURITY', p_schema, p_table);
    EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON %I.%I', p_schema, p_table);
    EXECUTE format(
        $ddl$
        CREATE POLICY tenant_isolation ON %I.%I
            USING (tenant_id = current_setting('app.tenant_id')::bigint)
            WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint)
        $ddl$,
        p_schema,
        p_table
    );
END;
$body$;

REVOKE ALL ON FUNCTION biz.apply_tenant_rls(text, text) FROM PUBLIC;

COMMENT ON FUNCTION biz.apply_tenant_rls(text, text) IS
    '启用 ENABLE + FORCE ROW LEVEL SECURITY，并创建 tenant_isolation。应用在每个事务内执行 SET LOCAL app.tenant_id。';
