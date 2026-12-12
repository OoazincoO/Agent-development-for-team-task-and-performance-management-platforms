"""SEC-20 双层隔离中的数据库层，以及 SEC-01 跨租户读写在 RLS 上的拦截。"""

from __future__ import annotations

import psycopg
import pytest
from psycopg import sql
from psycopg.rows import dict_row

from helpers import connect_as, set_tenant

TENANT_A = 101
TENANT_B = 102


def _rows(conn: psycopg.Connection, query: str) -> list[dict]:
    return list(conn.execute(query).fetchall())


def test_sec20_group_roles_are_nologin_and_nobypassrls(admin_conn):
    rows = admin_conn.execute(
        """
        SELECT rolname, rolcanlogin, rolbypassrls, rolsuper, rolpassword IS NULL AS no_password
        FROM pg_authid
        WHERE rolname IN ('app_rw', 'ai_ro', 'obs_ops', 'audit_owner')
        ORDER BY rolname
        """
    ).fetchall()
    assert [row["rolname"] for row in rows] == ["ai_ro", "app_rw", "audit_owner", "obs_ops"]
    assert all(not row["rolcanlogin"] for row in rows)
    assert all(not row["rolbypassrls"] for row in rows)
    assert all(not row["rolsuper"] for row in rows)
    assert all(row["no_password"] for row in rows)


def test_sec20_example_and_audit_tables_force_rls(admin_conn):
    rows = admin_conn.execute(
        """
        SELECT n.nspname AS schema_name, c.relname AS table_name,
               c.relrowsecurity AS enabled, c.relforcerowsecurity AS forced
        FROM pg_class AS c
        JOIN pg_namespace AS n ON n.oid = c.relnamespace
        WHERE n.nspname IN ('biz', 'audit') AND c.relkind = 'r'
        ORDER BY 1, 2
        """
    ).fetchall()
    found = {(row["schema_name"], row["table_name"]): row for row in rows}
    for key in (
        ("audit", "audit_log"),
        ("biz", "org_dept"),
        ("biz", "org_dept_closure"),
        ("biz", "role_permission"),
        ("biz", "sys_user"),
        ("biz", "tenant"),
        ("biz", "user_role"),
    ):
        assert found[key]["enabled"] is True
        assert found[key]["forced"] is True

    policies = admin_conn.execute(
        """
        SELECT schemaname, tablename, qual, with_check
        FROM pg_policies
        WHERE policyname = 'tenant_isolation'
        ORDER BY 1, 2
        """
    ).fetchall()
    assert {(row["schemaname"], row["tablename"]) for row in policies} >= {
        ("audit", "audit_log"),
        ("biz", "org_dept"),
        ("biz", "tenant"),
    }
    for row in policies:
        expression = f"{row['qual']} {row['with_check']}"
        assert "app.tenant_id" in expression
        assert "missing_ok" not in expression


@pytest.mark.parametrize("dsn_name", ["app_dsn", "ai_dsn"])
def test_sec20_sec01_login_role_reads_only_own_tasks(db, dsn_name):
    with connect_as(db, dsn_name) as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            rows = _rows(conn, "SELECT tenant_id, id, name FROM biz.org_dept ORDER BY id")
            assert [(row["tenant_id"], row["id"], row["name"]) for row in rows] == [
                (TENANT_A, 1, "dept-a")
            ]


@pytest.mark.parametrize("dsn_name", ["app_dsn", "ai_dsn"])
def test_sec20_sec01_login_role_reads_only_own_tenant_row(db, dsn_name):
    with connect_as(db, dsn_name) as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_B)
            rows = _rows(conn, "SELECT id, name FROM biz.tenant ORDER BY id")
            assert [(row["id"], row["name"]) for row in rows] == [(TENANT_B, "tenant-b")]


def test_sec20_obs_has_no_biz_privilege_by_default(db):
    with connect_as(db, "obs_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM biz.org_dept")
            assert exc.value.sqlstate == "42501"


def test_sec20_sec01_obs_is_constrained_when_select_is_granted(db):
    admin = psycopg.connect(db["admin_dsn"], autocommit=True)
    admin.execute("GRANT USAGE ON SCHEMA biz TO obs_ops")
    admin.execute("GRANT SELECT ON biz.org_dept, biz.tenant TO obs_ops")
    try:
        with connect_as(db, "obs_dsn") as conn:
            with conn.transaction(force_rollback=True):
                set_tenant(conn, TENANT_A)
                rows = _rows(conn, "SELECT tenant_id, id FROM biz.org_dept ORDER BY id")
                assert [(row["tenant_id"], row["id"]) for row in rows] == [(TENANT_A, 1)]
            with conn.transaction(force_rollback=True):
                with pytest.raises(psycopg.Error) as exc:
                    conn.execute("SELECT id FROM biz.org_dept")
                assert exc.value.sqlstate in {"42704", "22P02"}
    finally:
        admin.execute("REVOKE SELECT ON biz.org_dept, biz.tenant FROM obs_ops")
        admin.execute("REVOKE USAGE ON SCHEMA biz FROM obs_ops")
        admin.close()


def test_sec20_sec01_app_cannot_update_other_tenant(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            updated = conn.execute(
                "UPDATE biz.org_dept SET name = 'hacked' WHERE tenant_id = %s RETURNING id",
                (TENANT_B,),
            ).fetchall()
            assert updated == []
            own = conn.execute("SELECT name FROM biz.org_dept WHERE id = 1").fetchone()
            assert own["name"] == "dept-a"


def test_sec20_sec01_app_cannot_delete_other_tenant(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            deleted = conn.execute(
                "DELETE FROM biz.org_dept WHERE tenant_id = %s RETURNING id",
                (TENANT_B,),
            ).fetchall()
            assert deleted == []
            assert conn.execute("SELECT id FROM biz.org_dept").fetchall() == [{"id": 1}]


def test_sec20_sec01_app_cross_tenant_insert_is_rejected(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(
                    "INSERT INTO biz.org_dept (tenant_id, id, name) VALUES (%s, 9, 'x')",
                    (TENANT_B,),
                )
            assert exc.value.sqlstate == "42501"
            assert "row-level security" in str(exc.value).lower()


def test_sec20_sec01_app_cannot_move_row_to_other_tenant(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("UPDATE biz.org_dept SET tenant_id = %s WHERE id = 1", (TENANT_B,))
            assert exc.value.sqlstate == "42501"
            assert "row-level security" in str(exc.value).lower()


def test_sec20_app_can_insert_own_tenant_inside_transaction(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            conn.execute(
                "INSERT INTO biz.org_dept (tenant_id, id, name) VALUES (%s, 3, 'new')",
                (TENANT_A,),
            )
            ids = [row["id"] for row in _rows(conn, "SELECT id FROM biz.org_dept ORDER BY id")]
            assert ids == [1, 3]


@pytest.mark.parametrize(
    "statement",
    [
        "INSERT INTO biz.org_dept (tenant_id, id, name) VALUES (101, 4, 'ai')",
        "UPDATE biz.org_dept SET name = 'ai' WHERE id = 1",
        "DELETE FROM biz.org_dept WHERE id = 1",
    ],
)
def test_sec20_ai_cannot_write_business_tables(db, statement):
    with connect_as(db, "ai_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(statement)
            assert exc.value.sqlstate == "42501"


@pytest.mark.parametrize("dsn_name", ["app_dsn", "ai_dsn"])
def test_sec20_missing_tenant_setting_errors_on_select(db, dsn_name):
    with connect_as(db, dsn_name) as conn:
        with conn.transaction(force_rollback=True):
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM biz.org_dept")
            assert exc.value.sqlstate == "42704"


@pytest.mark.parametrize("dsn_name", ["app_dsn", "ai_dsn"])
def test_sec20_missing_tenant_setting_errors_on_tenant_table(db, dsn_name):
    with connect_as(db, dsn_name) as conn:
        with conn.transaction(force_rollback=True):
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM biz.tenant")
            assert exc.value.sqlstate == "42704"


def test_sec20_missing_tenant_setting_errors_on_insert(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(
                    "INSERT INTO biz.org_dept (tenant_id, id, name) VALUES (101, 5, 'x')"
                )
            assert exc.value.sqlstate == "42704"


@pytest.mark.parametrize("raw_value", ["", "not-a-number"])
def test_sec20_invalid_tenant_setting_errors(db, raw_value):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            conn.execute("SELECT set_config('app.tenant_id', %s, true)", (raw_value,))
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM biz.org_dept")
            assert exc.value.sqlstate == "22P02"


def test_sec20_set_local_does_not_leak_to_next_transaction(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            assert conn.execute("SELECT current_setting('app.tenant_id') AS tenant_id").fetchone()["tenant_id"] == str(TENANT_A)
        with conn.transaction(force_rollback=True):
            # 自定义 GUC 在 SET LOCAL 回滚后不会回到“未定义”，而是变成空字符串。
            # 空字符串无法 cast 成 bigint，查询仍然失败，不会沿用上一个租户。
            current = conn.execute("SELECT current_setting('app.tenant_id', true) AS tenant_id").fetchone()
            assert current["tenant_id"] in (None, "")
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM biz.org_dept")
            assert exc.value.sqlstate in {"42704", "22P02"}


def test_sec20_force_rls_constrains_table_owner(db):
    admin = psycopg.connect(db["admin_dsn"], autocommit=True, row_factory=dict_row)
    original = admin.execute(
        "SELECT tableowner FROM pg_tables WHERE schemaname = 'biz' AND tablename = 'org_dept'"
    ).fetchone()["tableowner"]
    admin.execute("ALTER TABLE biz.org_dept OWNER TO sec_app")
    try:
        owner = admin.execute(
            "SELECT tableowner FROM pg_tables WHERE schemaname = 'biz' AND tablename = 'org_dept'"
        ).fetchone()["tableowner"]
        assert owner == "sec_app"
        with connect_as(db, "app_dsn") as conn:
            with conn.transaction(force_rollback=True):
                set_tenant(conn, TENANT_A)
                rows = _rows(conn, "SELECT tenant_id, id FROM biz.org_dept ORDER BY id")
                assert [(row["tenant_id"], row["id"]) for row in rows] == [(TENANT_A, 1)]
            with conn.transaction(force_rollback=True):
                with pytest.raises(psycopg.Error) as exc:
                    conn.execute("SELECT id FROM biz.org_dept")
                assert exc.value.sqlstate in {"42704", "22P02"}
    finally:
        admin.execute(sql.SQL("ALTER TABLE biz.org_dept OWNER TO {}").format(sql.Identifier(original)))
        admin.close()


def test_sec20_owner_cannot_disable_rls_with_row_security_off(db):
    admin = psycopg.connect(db["admin_dsn"], autocommit=True, row_factory=dict_row)
    original = admin.execute(
        "SELECT tableowner FROM pg_tables WHERE schemaname = 'biz' AND tablename = 'org_dept'"
    ).fetchone()["tableowner"]
    admin.execute("ALTER TABLE biz.org_dept OWNER TO sec_app")
    try:
        with connect_as(db, "app_dsn") as conn:
            with conn.transaction(force_rollback=True):
                conn.execute("SET LOCAL row_security = off")
                set_tenant(conn, TENANT_A)
                with pytest.raises(psycopg.Error) as exc:
                    conn.execute("SELECT tenant_id, id FROM biz.org_dept")
                assert exc.value.sqlstate == "42501"
    finally:
        admin.execute(sql.SQL("ALTER TABLE biz.org_dept OWNER TO {}").format(sql.Identifier(original)))
        admin.close()


def test_sec20_non_owner_role_is_also_forced(db, admin_conn):
    owner = admin_conn.execute(
        "SELECT tableowner FROM pg_tables WHERE schemaname = 'biz' AND tablename = 'org_dept'"
    ).fetchone()["tableowner"]
    assert owner != "sec_ai"
    with connect_as(db, "ai_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            hidden = conn.execute(
                "SELECT id FROM biz.org_dept WHERE tenant_id = %s",
                (TENANT_B,),
            ).fetchall()
            assert hidden == []


def test_sec20_audit_log_reads_are_tenant_scoped(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            conn.execute(
                """
                SELECT audit.append_audit_log(
                    p_tenant_id => %s,
                    p_action => 'task.read',
                    p_actor_user_id => 1,
                    p_id => 1,
                    p_result => 'SUCCESS'
                )
                """,
                (TENANT_A,),
            )
            own = conn.execute("SELECT tenant_id FROM audit.audit_log").fetchall()
            assert own and all(row["tenant_id"] == TENANT_A for row in own)
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_B)
            conn.execute(
                """
                SELECT audit.append_audit_log(
                    p_tenant_id => %s,
                    p_action => 'task.read',
                    p_actor_user_id => 2,
                    p_id => 1,
                    p_result => 'SUCCESS'
                )
                """,
                (TENANT_B,),
            )
            visible = [row["tenant_id"] for row in conn.execute("SELECT tenant_id FROM audit.audit_log").fetchall()]
            assert visible == [TENANT_B]
        with conn.transaction(force_rollback=True):
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM audit.audit_log")
            assert exc.value.sqlstate in {"42704", "22P02"}


def test_sec20_audit_owner_select_is_still_tenant_scoped(db):
    with connect_as(db, "audit_dsn") as conn:
        with conn.transaction(force_rollback=True):
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM audit.audit_log")
            assert exc.value.sqlstate == "42704"
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            rows = conn.execute("SELECT tenant_id FROM audit.audit_log").fetchall()
            assert all(row["tenant_id"] == TENANT_A for row in rows)
