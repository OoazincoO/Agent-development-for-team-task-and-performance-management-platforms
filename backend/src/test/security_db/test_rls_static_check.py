"""SEC-21：迁移静态检查。带 tenant_id 的表必须 ENABLE、FORCE RLS，并且策略不带 missing_ok。"""

from __future__ import annotations

from rls_static_check import check_migrations, check_sql

TEMPLATE = """
CREATE FUNCTION biz.apply_tenant_rls(p_schema text, p_table text)
RETURNS void LANGUAGE plpgsql AS $body$
BEGIN
    EXECUTE format('ALTER TABLE %I.%I ENABLE ROW LEVEL SECURITY', p_schema, p_table);
    EXECUTE format('ALTER TABLE %I.%I FORCE ROW LEVEL SECURITY', p_schema, p_table);
    EXECUTE format($ddl$
        CREATE POLICY tenant_isolation ON %I.%I
            USING (tenant_id = current_setting('app.tenant_id')::bigint)
            WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint)
    $ddl$, p_schema, p_table);
END;
$body$;
"""


def test_sec21_real_migrations_pass():
    assert check_migrations() == []


def test_sec21_table_without_tenant_id_does_not_require_rls():
    sql = """
    CREATE TABLE biz.lookup (id BIGINT PRIMARY KEY, name TEXT NOT NULL);
    """
    assert check_sql(sql) == []


def test_sec21_commented_table_is_ignored():
    sql = """
    -- CREATE TABLE biz.note (tenant_id BIGINT NOT NULL, id BIGINT NOT NULL);
    CREATE TABLE biz.lookup (id BIGINT PRIMARY KEY);
    """
    assert check_sql(sql) == []


def test_sec21_missing_rls_fails():
    sql = """
    CREATE TABLE biz.note (
        tenant_id BIGINT NOT NULL,
        id BIGINT NOT NULL,
        PRIMARY KEY (tenant_id, id)
    );
    """
    errors = check_sql(sql)
    assert any("biz.note" in error and "ENABLE ROW LEVEL SECURITY" in error for error in errors)
    assert any("FORCE ROW LEVEL SECURITY" in error for error in errors)
    assert any("tenant_isolation" in error for error in errors)


def test_sec21_enable_without_force_fails():
    sql = """
    CREATE TABLE biz.note (
        tenant_id BIGINT NOT NULL,
        id BIGINT NOT NULL
    );
    ALTER TABLE biz.note ENABLE ROW LEVEL SECURITY;
    CREATE POLICY tenant_isolation ON biz.note
        USING (tenant_id = current_setting('app.tenant_id')::bigint)
        WITH CHECK (tenant_id = current_setting('app.tenant_id')::bigint);
    """
    errors = check_sql(sql)
    assert any("FORCE ROW LEVEL SECURITY" in error for error in errors)
    assert not any("ENABLE ROW LEVEL SECURITY" in error for error in errors)


def test_sec21_missing_ok_policy_fails():
    sql = """
    CREATE TABLE biz.note (
        tenant_id BIGINT NOT NULL,
        id BIGINT NOT NULL
    );
    ALTER TABLE biz.note ENABLE ROW LEVEL SECURITY;
    ALTER TABLE biz.note FORCE ROW LEVEL SECURITY;
    CREATE POLICY tenant_isolation ON biz.note
        USING (tenant_id = current_setting('app.tenant_id', true)::bigint)
        WITH CHECK (tenant_id = current_setting('app.tenant_id', true)::bigint);
    """
    errors = check_sql(sql)
    assert any("missing_ok" in error for error in errors)


def test_sec21_apply_function_covers_a_tenant_table():
    sql = TEMPLATE + """
    CREATE TABLE biz.note (
        tenant_id BIGINT NOT NULL,
        id BIGINT NOT NULL,
        PRIMARY KEY (tenant_id, id)
    );
    SELECT biz.apply_tenant_rls('biz', 'note');
    """
    assert check_sql(sql) == []


def test_sec21_interpolation_and_password_fail():
    sql = """
    CREATE TABLE biz.note (
        tenant_id BIGINT NOT NULL,
        id BIGINT NOT NULL
    );
    SELECT 'unsafe-' || '${name}';
    CREATE ROLE bad LOGIN PASSWORD 'x';
    """
    errors = check_sql(sql)
    assert any("PASSWORD" in error for error in errors)
    assert any("${" in error or "interpolation" in error for error in errors)
