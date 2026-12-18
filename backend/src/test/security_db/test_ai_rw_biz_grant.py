"""ai_rw 只能按列读取当前租户的账号状态和部门闭包，不能读机密列，也不能写。"""

from __future__ import annotations

import os
import subprocess
from pathlib import Path

import psycopg
import pytest

from helpers import connect_as, set_tenant

REPO_ROOT = Path(__file__).resolve().parents[4]
MIGRATION = (
    REPO_ROOT
    / "backend"
    / "app"
    / "src"
    / "main"
    / "resources"
    / "db"
    / "migration"
    / "V206__biz_column_select_ai_rw.sql"
)

TENANT_A = 101
TENANT_B = 102

GRANTED_COLUMNS = {
    "biz.sys_user": ("tenant_id", "id", "status", "scope_ver", "dept_id"),
    "biz.org_dept_closure": ("tenant_id", "ancestor_id", "descendant_id", "depth"),
    "biz.org_dept": ("tenant_id", "id", "deleted"),
}
DENIED_COLUMNS = {
    "biz.sys_user": ("password_hash", "totp_secret_enc", "email_enc", "email_hmac", "name"),
    "biz.org_dept": ("name", "parent_id", "leader_id", "created_at"),
}
TABLES = ("biz.sys_user", "biz.org_dept_closure", "biz.org_dept")
TABLE_PRIVILEGES = ("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE")


def _psql(db: dict[str, str], script: str) -> None:
    completed = subprocess.run(
        [
            "psql",
            db["admin_dsn"],
            "-v",
            "ON_ERROR_STOP=1",
            "-X",
            "-q",
            "-v",
            f"migration={MIGRATION}",
        ],
        input=script,
        check=False,
        capture_output=True,
        text=True,
        env={**os.environ, "PGPASSWORD": os.environ.get("PGPASSWORD", "local-demo-only")},
    )
    if completed.returncode != 0:
        raise AssertionError(f"psql failed\n{completed.stdout}\n{completed.stderr}")


@pytest.fixture
def scoped_rows(db):
    admin = psycopg.connect(db["admin_dsn"], autocommit=True)
    admin.execute("DELETE FROM biz.sys_user WHERE id IN (1001, 1002)")
    admin.execute(
        """
        DELETE FROM biz.org_dept_closure
        WHERE (tenant_id, ancestor_id, descendant_id) IN (
            (101, 1, 1), (101, 1, 11), (101, 11, 11), (102, 2, 2)
        )
        """
    )
    admin.execute("DELETE FROM biz.org_dept WHERE tenant_id = 101 AND id = 11")
    admin.execute(
        """
        INSERT INTO biz.org_dept (tenant_id, id, name, deleted) VALUES
            (101, 11, 'dept-a-closed', true)
        """
    )
    admin.execute(
        """
        INSERT INTO biz.org_dept_closure (tenant_id, ancestor_id, descendant_id, depth) VALUES
            (101, 1, 1, 0),
            (101, 1, 11, 1),
            (101, 11, 11, 0),
            (102, 2, 2, 0)
        """
    )
    admin.execute(
        """
        INSERT INTO biz.sys_user (
            tenant_id, id, email_hmac, email_enc, name, password_hash,
            dept_id, status, scope_ver, totp_secret_enc
        ) VALUES
            (101, 1001, %s, %s, 'user-a', 'hash-a', 1, 1, 7, %s),
            (102, 1002, %s, %s, 'user-b', 'hash-b', 2, 2, 8, %s)
        """,
        (b"\x01", b"\x11", b"\xaa", b"\x02", b"\x12", b"\xbb"),
    )
    try:
        yield
    finally:
        admin.execute("DELETE FROM biz.sys_user WHERE id IN (1001, 1002)")
        admin.execute(
            """
            DELETE FROM biz.org_dept_closure
            WHERE (tenant_id, ancestor_id, descendant_id) IN (
                (101, 1, 1), (101, 1, 11), (101, 11, 11), (102, 2, 2)
            )
            """
        )
        admin.execute("DELETE FROM biz.org_dept WHERE tenant_id = 101 AND id = 11")
        admin.close()


def test_ai_rw_has_column_select_only_and_is_not_in_ai_ro(admin_conn):
    role = admin_conn.execute(
        """
        SELECT rolcanlogin, rolbypassrls, rolsuper, rolpassword IS NULL AS no_password
        FROM pg_authid
        WHERE rolname = 'ai_rw'
        """
    ).fetchone()
    assert role["rolcanlogin"] is False
    assert role["rolbypassrls"] is False
    assert role["rolsuper"] is False
    assert role["no_password"] is True

    membership = admin_conn.execute(
        """
        SELECT granted.rolname
        FROM pg_auth_members AS member_of
        JOIN pg_roles AS granted ON granted.oid = member_of.roleid
        JOIN pg_roles AS subject ON subject.oid = member_of.member
        WHERE subject.rolname = 'ai_rw'
        ORDER BY granted.rolname
        """
    ).fetchall()
    assert [row["rolname"] for row in membership] == []
    assert admin_conn.execute(
        "SELECT pg_has_role('ai_rw', 'ai_ro', 'member') AS member"
    ).fetchone()["member"] is False

    schema = admin_conn.execute(
        """
        SELECT
            has_schema_privilege('ai_rw', 'biz', 'USAGE') AS can_use,
            has_schema_privilege('ai_rw', 'biz', 'CREATE') AS can_create
        """
    ).fetchone()
    assert schema["can_use"] is True
    assert schema["can_create"] is False

    for table, columns in GRANTED_COLUMNS.items():
        for column in columns:
            allowed = admin_conn.execute(
                "SELECT has_column_privilege('ai_rw', %s, %s, 'SELECT') AS allowed",
                (table, column),
            ).fetchone()["allowed"]
            assert allowed is True, f"{table}.{column}"
        for privilege in TABLE_PRIVILEGES:
            allowed = admin_conn.execute(
                "SELECT has_table_privilege('ai_rw', %s, %s) AS allowed",
                (table, privilege),
            ).fetchone()["allowed"]
            assert allowed is False, f"{table} {privilege}"

    for table, columns in DENIED_COLUMNS.items():
        for column in columns:
            allowed = admin_conn.execute(
                "SELECT has_column_privilege('ai_rw', %s, %s, 'SELECT') AS allowed",
                (table, column),
            ).fetchone()["allowed"]
            assert allowed is False, f"{table}.{column}"

    for table in TABLES:
        for privilege in ("INSERT", "UPDATE"):
            allowed = admin_conn.execute(
                "SELECT has_column_privilege('ai_rw', %s, 'tenant_id', %s) AS allowed",
                (table, privilege),
            ).fetchone()["allowed"]
            assert allowed is False, f"{table}.tenant_id {privilege}"


def test_ai_rw_reads_granted_columns_for_current_tenant_only(db, scoped_rows):
    with connect_as(db, "ai_rw_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            users = conn.execute(
                """
                SELECT tenant_id, id, status, scope_ver, dept_id
                FROM biz.sys_user
                ORDER BY id
                """
            ).fetchall()
            assert users == [
                {
                    "tenant_id": TENANT_A,
                    "id": 1001,
                    "status": 1,
                    "scope_ver": 7,
                    "dept_id": 1,
                }
            ]
            assert conn.execute(
                "SELECT id FROM biz.sys_user WHERE tenant_id = %s",
                (TENANT_B,),
            ).fetchall() == []

            closure = conn.execute(
                """
                SELECT tenant_id, ancestor_id, descendant_id, depth
                FROM biz.org_dept_closure
                ORDER BY ancestor_id, descendant_id
                """
            ).fetchall()
            assert closure == [
                {"tenant_id": TENANT_A, "ancestor_id": 1, "descendant_id": 1, "depth": 0},
                {"tenant_id": TENANT_A, "ancestor_id": 1, "descendant_id": 11, "depth": 1},
                {"tenant_id": TENANT_A, "ancestor_id": 11, "descendant_id": 11, "depth": 0},
            ]

            depts = conn.execute(
                """
                SELECT tenant_id, id, deleted
                FROM biz.org_dept
                ORDER BY id
                """
            ).fetchall()
            assert depts == [
                {"tenant_id": TENANT_A, "id": 1, "deleted": False},
                {"tenant_id": TENANT_A, "id": 11, "deleted": True},
            ]

            visible = conn.execute(
                """
                SELECT c.descendant_id
                FROM biz.org_dept_closure AS c
                JOIN biz.org_dept AS d
                  ON d.tenant_id = c.tenant_id AND d.id = c.descendant_id
                WHERE c.ancestor_id = 1 AND d.deleted = false
                ORDER BY c.depth, c.descendant_id
                """
            ).fetchall()
            assert [row["descendant_id"] for row in visible] == [1]

        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_B)
            users = conn.execute(
                "SELECT tenant_id, id, status, scope_ver, dept_id FROM biz.sys_user ORDER BY id"
            ).fetchall()
            assert users == [
                {
                    "tenant_id": TENANT_B,
                    "id": 1002,
                    "status": 2,
                    "scope_ver": 8,
                    "dept_id": 2,
                }
            ]
            depts = conn.execute(
                "SELECT tenant_id, id FROM biz.org_dept ORDER BY id"
            ).fetchall()
            assert depts == [{"tenant_id": TENANT_B, "id": 2}]
            closure = conn.execute(
                "SELECT descendant_id FROM biz.org_dept_closure ORDER BY descendant_id"
            ).fetchall()
            assert closure == [{"descendant_id": 2}]


def test_ai_rw_without_tenant_setting_cannot_read(db, scoped_rows):
    with connect_as(db, "ai_rw_dsn") as conn:
        with conn.transaction(force_rollback=True):
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id, status FROM biz.sys_user")
            assert exc.value.sqlstate == "42704"


@pytest.mark.parametrize(
    "statement",
    [
        "SELECT password_hash FROM biz.sys_user",
        "SELECT totp_secret_enc FROM biz.sys_user",
        "SELECT email_enc FROM biz.sys_user",
        "SELECT id, password_hash FROM biz.sys_user",
        "SELECT * FROM biz.sys_user",
        "SELECT name FROM biz.org_dept",
        "SELECT * FROM biz.org_dept",
        "SELECT id FROM biz.tenant",
        "SELECT user_id FROM biz.user_role",
    ],
)
def test_ai_rw_cannot_read_ungranted_columns_or_other_biz_tables(db, scoped_rows, statement):
    with connect_as(db, "ai_rw_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(statement)
            assert exc.value.sqlstate == "42501"


@pytest.mark.parametrize(
    "statement",
    [
        "INSERT INTO biz.sys_user (tenant_id, id, email_hmac, email_enc, name, password_hash, dept_id, status) VALUES (101, 9, '\\x09', '\\x19', 'x', 'h', 1, 1)",
        "UPDATE biz.sys_user SET status = 2 WHERE id = 1001",
        "DELETE FROM biz.sys_user WHERE id = 1001",
        "INSERT INTO biz.org_dept_closure (tenant_id, ancestor_id, descendant_id, depth) VALUES (101, 1, 1, 0)",
        "UPDATE biz.org_dept_closure SET depth = 9 WHERE ancestor_id = 1",
        "DELETE FROM biz.org_dept_closure WHERE ancestor_id = 1",
        "INSERT INTO biz.org_dept (tenant_id, id, name) VALUES (101, 19, 'x')",
        "UPDATE biz.org_dept SET deleted = true WHERE id = 1",
        "DELETE FROM biz.org_dept WHERE id = 1",
    ],
)
def test_ai_rw_cannot_write_scoped_tables(db, scoped_rows, statement):
    with connect_as(db, "ai_rw_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, TENANT_A)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(statement)
            assert exc.value.sqlstate == "42501"


def test_v206_keeps_login_and_password_when_role_already_exists(db):
    _psql(
        db,
        f"""
        BEGIN;
        ALTER ROLE ai_rw WITH LOGIN PASSWORD 'order-test-secret';
        \\i :migration
        DO $check$
        DECLARE
            can_login boolean;
            has_password boolean;
            bypass boolean;
        BEGIN
            SELECT rolcanlogin, rolpassword IS NOT NULL, rolbypassrls
              INTO can_login, has_password, bypass
              FROM pg_authid
             WHERE rolname = 'ai_rw';
            IF can_login IS DISTINCT FROM true THEN
                RAISE EXCEPTION 'V206 changed LOGIN';
            END IF;
            IF has_password IS DISTINCT FROM true THEN
                RAISE EXCEPTION 'V206 changed the password';
            END IF;
            IF bypass IS DISTINCT FROM false THEN
                RAISE EXCEPTION 'V206 changed BYPASSRLS';
            END IF;
            IF NOT has_column_privilege('ai_rw', 'biz.sys_user', 'scope_ver', 'SELECT') THEN
                RAISE EXCEPTION 'column grant missing after reapply';
            END IF;
            IF has_table_privilege('ai_rw', 'biz.sys_user', 'INSERT') THEN
                RAISE EXCEPTION 'table insert was granted';
            END IF;
            IF pg_has_role('ai_rw', 'ai_ro', 'member') THEN
                RAISE EXCEPTION 'ai_rw became a member of ai_ro';
            END IF;
        END
        $check$;
        ROLLBACK;
        """,
    )


def test_v206_creates_nologin_role_when_missing(db):
    _psql(
        db,
        f"""
        BEGIN;
        DO $drop$
        DECLARE
            member_name text;
        BEGIN
            FOR member_name IN
                SELECT member_role.rolname
                FROM pg_auth_members AS membership
                JOIN pg_roles AS granted ON granted.oid = membership.roleid
                JOIN pg_roles AS member_role ON member_role.oid = membership.member
                WHERE granted.rolname = 'ai_rw'
            LOOP
                EXECUTE format('REVOKE ai_rw FROM %I', member_name);
            END LOOP;
        END
        $drop$;
        DROP OWNED BY ai_rw;
        DROP ROLE ai_rw;
        \\i :migration
        DO $check$
        DECLARE
            can_login boolean;
            has_password boolean;
            bypass boolean;
        BEGIN
            SELECT rolcanlogin, rolpassword IS NOT NULL, rolbypassrls
              INTO can_login, has_password, bypass
              FROM pg_authid
             WHERE rolname = 'ai_rw';
            IF can_login IS DISTINCT FROM false THEN
                RAISE EXCEPTION 'missing-role path created a LOGIN role';
            END IF;
            IF has_password IS DISTINCT FROM false THEN
                RAISE EXCEPTION 'missing-role path set a password';
            END IF;
            IF bypass IS DISTINCT FROM false THEN
                RAISE EXCEPTION 'missing-role path set BYPASSRLS';
            END IF;
            IF NOT has_schema_privilege('ai_rw', 'biz', 'USAGE') THEN
                RAISE EXCEPTION 'schema usage missing';
            END IF;
            IF NOT has_column_privilege('ai_rw', 'biz.sys_user', 'dept_id', 'SELECT') THEN
                RAISE EXCEPTION 'sys_user column grant missing';
            END IF;
            IF NOT has_column_privilege('ai_rw', 'biz.org_dept_closure', 'depth', 'SELECT') THEN
                RAISE EXCEPTION 'closure column grant missing';
            END IF;
            IF NOT has_column_privilege('ai_rw', 'biz.org_dept', 'deleted', 'SELECT') THEN
                RAISE EXCEPTION 'org_dept column grant missing';
            END IF;
            IF has_column_privilege('ai_rw', 'biz.sys_user', 'password_hash', 'SELECT') THEN
                RAISE EXCEPTION 'password_hash was granted';
            END IF;
            IF pg_has_role('ai_rw', 'ai_ro', 'member') THEN
                RAISE EXCEPTION 'ai_rw became a member of ai_ro';
            END IF;
        END
        $check$;
        ROLLBACK;
        """,
    )
