"""V207：网关角色 llmgw_rw 的最小授权、交接函数，以及 ai_rw 写 obs 链路表的授权。"""

from __future__ import annotations

import os
import secrets
import subprocess
from pathlib import Path

import psycopg
import pytest
from psycopg import sql
from psycopg.rows import dict_row

from helpers import connect_as, set_tenant

REPO_ROOT = Path(__file__).resolve().parents[4]
MIGRATION_DIR = REPO_ROOT / "backend" / "app" / "src" / "main" / "resources" / "db" / "migration"
MIGRATION = MIGRATION_DIR / "V207__gateway_role_and_ai_rw_obs_grants.sql"
GATEWAY_V1 = REPO_ROOT / "llm-gateway" / "src" / "main" / "resources" / "db" / "migration" / "V1__llmgw_credential_and_usage.sql"

TENANT_A = 101
TENANT_B = 102

USAGE_INSERT = """
INSERT INTO obs.llm_usage (
    gateway_request_id, tenant_id, feature, model_requested, logical_model,
    model_config_version, call_mode, trigger_type, quota_pool, duration_ms, status, started_at
) VALUES (%s, %s, 'DECOMPOSE', 'chat', 'CHAT', 1, 'LIVE', 'USER', 'MANUAL', 1, 'OK', now())
"""
TRACE_INSERT = """
INSERT INTO obs.ai_trace (trace_id, tenant_id, feature, trigger_type, started_at)
VALUES (%s, %s, 'DECOMPOSE', 'USER', now())
"""
SPAN_INSERT = """
INSERT INTO obs.ai_span (span_id, trace_id, tenant_id, span_type, name, seq, feature, status, started_at, duration_ms)
VALUES (%s, %s, %s, 'llm', 'chat', 1, 'DECOMPOSE', 'OK', now(), 1)
"""


def _psql_as_admin(db: dict[str, str], args: list[str]) -> subprocess.CompletedProcess:
    return subprocess.run(
        ["psql", db["admin_dsn"], "-X", "-q", *args],
        check=False,
        capture_output=True,
        text=True,
        env={**os.environ, "PGPASSWORD": os.environ.get("PGPASSWORD", "local-demo-only")},
    )


@pytest.fixture(scope="module")
def llmgw_dsn(db):
    """llmgw_rw 由 V207 建成 LOGIN、无口令。测试里临时设口令，再直连。"""
    password = secrets.token_urlsafe(24)
    admin = psycopg.connect(db["admin_dsn"], autocommit=True)
    try:
        admin.execute(sql.SQL("ALTER ROLE llmgw_rw LOGIN PASSWORD {}").format(sql.Literal(password)))
    finally:
        admin.close()
    info = psycopg.conninfo.conninfo_to_dict(db["admin_dsn"])
    return psycopg.conninfo.make_conninfo(
        host=info.get("host", "localhost"),
        port=info.get("port", "5432"),
        dbname=info["dbname"],
        user="llmgw_rw",
        password=password,
    )


def _connect_llmgw(llmgw_dsn: str) -> psycopg.Connection:
    return psycopg.connect(llmgw_dsn, row_factory=dict_row)


def _relations(admin_conn) -> dict[str, tuple[str, str]]:
    rows = admin_conn.execute(
        """
        SELECT c.relname, c.relkind, pg_get_userbyid(c.relowner) AS owner
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'obs' AND c.relname IN ('llm_usage', 'llm_usage_hold')
        """
    ).fetchall()
    return {row["relname"]: (row["relkind"], row["owner"]) for row in rows}


def test_llmgw_rw_is_login_nobypassrls_without_password(admin_conn):
    role = admin_conn.execute(
        "SELECT rolcanlogin, rolbypassrls, rolsuper FROM pg_roles WHERE rolname = 'llmgw_rw'"
    ).fetchone()
    assert role is not None
    assert role["rolbypassrls"] is False
    assert role["rolsuper"] is False
    assert role["rolcanlogin"] is True
    # 迁移文件本身不写口令。
    assert "PASSWORD '" not in MIGRATION.read_text(encoding="utf-8").upper()


def test_schemas_are_not_owned_by_llmgw_rw(admin_conn):
    rows = admin_conn.execute(
        """
        SELECT nspname, pg_get_userbyid(nspowner) AS owner
        FROM pg_namespace WHERE nspname IN ('llmgw', 'obs')
        """
    ).fetchall()
    assert {row["nspname"] for row in rows} == {"llmgw", "obs"}
    assert all(row["owner"] != "llmgw_rw" for row in rows)


def test_llmgw_rw_can_run_gateway_v1_schema_statements(db, llmgw_dsn):
    # 模拟后端先迁移、网关后启动：schema 已存在，CREATE SCHEMA IF NOT EXISTS 仍要求数据库级 CREATE。
    with _connect_llmgw(llmgw_dsn) as conn:
        conn.execute("CREATE SCHEMA IF NOT EXISTS llmgw")
        conn.execute("CREATE SCHEMA IF NOT EXISTS obs")
        conn.rollback()


def test_llmgw_rw_database_create_does_not_read_biz(llmgw_dsn):
    with _connect_llmgw(llmgw_dsn) as conn:
        assert conn.execute(
            "SELECT has_database_privilege(current_user, current_database(), 'CREATE') AS ok"
        ).fetchone()["ok"] is True
        for table in ("biz.sys_user", "biz.tenant", "biz.org_dept"):
            with pytest.raises(psycopg.errors.InsufficientPrivilege):
                conn.execute(f"SELECT 1 FROM {table} LIMIT 1")
            conn.rollback()


def test_llmgw_rw_cannot_read_audit_tables_but_can_append(llmgw_dsn):
    with _connect_llmgw(llmgw_dsn) as conn:
        # 没有权限时，RLS 策略先求值 app.tenant_id 也会报错；设置租户后应是权限不足。
        with pytest.raises((psycopg.errors.InsufficientPrivilege, psycopg.errors.UndefinedObject)):
            conn.execute("SELECT 1 FROM audit.audit_log LIMIT 1")
        conn.rollback()
        set_tenant(conn, TENANT_A)
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute("SELECT 1 FROM audit.audit_log LIMIT 1")
        conn.rollback()
        set_tenant(conn, TENANT_A)
        row = conn.execute(
            "SELECT (audit.append_audit_log(%s, %s, 'credential.update', 'SUCCESS')).id AS id",
            (TENANT_A, 920701),
        ).fetchone()
        assert row["id"] == 920701
        conn.rollback()


def test_llmgw_rw_inserts_usage_only_for_current_tenant(llmgw_dsn):
    with _connect_llmgw(llmgw_dsn) as conn:
        set_tenant(conn, TENANT_A)
        conn.execute(USAGE_INSERT, ("01V207AAAAAAAAAAAAAAAAAAAA", TENANT_A))
        conn.rollback()

        set_tenant(conn, TENANT_A)
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute(USAGE_INSERT, ("01V207BBBBBBBBBBBBBBBBBBBB", TENANT_B))
        conn.rollback()

        set_tenant(conn, TENANT_A)
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute("SELECT 1 FROM obs.llm_usage LIMIT 1")
        conn.rollback()
        set_tenant(conn, TENANT_A)
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute("DELETE FROM obs.llm_usage")
        conn.rollback()


def test_llmgw_rw_cannot_rename_partitioned_usage_directly(llmgw_dsn):
    with _connect_llmgw(llmgw_dsn) as conn:
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute("ALTER TABLE obs.llm_usage RENAME TO llm_usage_hold")
        conn.rollback()


def test_handoff_functions_are_security_definer_owned_by_obs_owner(admin_conn):
    rows = admin_conn.execute(
        """
        SELECT p.proname, pg_get_userbyid(p.proowner) AS owner, p.prosecdef, p.proconfig,
               EXISTS (
                   SELECT 1 FROM aclexplode(COALESCE(p.proacl, acldefault('f', p.proowner))) a
                   WHERE a.grantee = 0 AND a.privilege_type = 'EXECUTE'
               ) AS public_execute
        FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'obs'
          AND p.proname IN ('park_llm_usage_for_gateway', 'restore_llm_usage_hold')
        """
    ).fetchall()
    assert len(rows) == 2
    for row in rows:
        assert row["owner"] == "obs_owner"
        assert row["prosecdef"] is True
        assert any(item.replace(" ", "") == "search_path=pg_catalog,obs" for item in row["proconfig"])
        assert row["public_execute"] is False


def test_ai_rw_cannot_execute_handoff_functions(db):
    with connect_as(db, "ai_rw_dsn") as conn:
        for fn in ("obs.park_llm_usage_for_gateway()", "obs.restore_llm_usage_hold()"):
            with pytest.raises(psycopg.errors.InsufficientPrivilege):
                conn.execute(f"SELECT {fn}")
            conn.rollback()


def _restore_if_parked(admin_conn) -> None:
    admin_conn.rollback()
    state = _relations(admin_conn)
    if "llm_usage_hold" in state:
        if "llm_usage" in state:
            admin_conn.execute("DROP TABLE obs.llm_usage")
        admin_conn.execute("SELECT obs.restore_llm_usage_hold()")
    admin_conn.commit()


def test_handoff_park_v1_drop_restore(db, admin_conn, llmgw_dsn):
    """后端先迁移、网关后首次启动：让开分区表，网关以 llmgw_rw 跑 V1，删掉自己建的空表，再恢复。"""
    try:
        with _connect_llmgw(llmgw_dsn) as conn:
            conn.execute("SELECT obs.park_llm_usage_for_gateway()")
            conn.commit()
        state = _relations(admin_conn)
        assert state["llm_usage_hold"] == ("p", "obs_owner")
        assert "llm_usage" not in state

        with _connect_llmgw(llmgw_dsn) as conn:
            with pytest.raises(psycopg.errors.ObjectNotInPrerequisiteState, match="已存在"):
                conn.execute("SELECT obs.park_llm_usage_for_gateway()")
            conn.rollback()

        completed = subprocess.run(
            ["psql", llmgw_dsn, "-X", "-q", "-v", "ON_ERROR_STOP=1", "-f", str(GATEWAY_V1)],
            check=False,
            capture_output=True,
            text=True,
        )
        assert completed.returncode == 0, completed.stderr
        state = _relations(admin_conn)
        assert state["llm_usage"] == ("r", "llmgw_rw")
        assert state["llm_usage_hold"] == ("p", "obs_owner")

        with _connect_llmgw(llmgw_dsn) as conn:
            with pytest.raises(psycopg.errors.ObjectNotInPrerequisiteState, match="仍然存在"):
                conn.execute("SELECT obs.restore_llm_usage_hold()")
            conn.rollback()
            # 网关删表前的三项确认：hold 存在、当前表未分区、当前表为空。
            checks = conn.execute(
                """
                SELECT to_regclass('obs.llm_usage_hold') IS NOT NULL AS hold_exists,
                       (SELECT c.relkind FROM pg_class c WHERE c.oid = to_regclass('obs.llm_usage')) = 'r' AS plain,
                       (SELECT count(*) FROM obs.llm_usage) = 0 AS empty
                """
            ).fetchone()
            assert checks == {"hold_exists": True, "plain": True, "empty": True}
            conn.execute("DROP TABLE obs.llm_usage")
            conn.execute("SELECT obs.restore_llm_usage_hold()")
            conn.commit()

        state = _relations(admin_conn)
        assert state["llm_usage"] == ("p", "obs_owner")
        assert "llm_usage_hold" not in state
        restored = admin_conn.execute(
            """
            SELECT relrowsecurity, relforcerowsecurity,
                   (SELECT count(*) FROM pg_inherits WHERE inhparent = 'obs.llm_usage'::regclass) AS parts,
                   EXISTS (
                       SELECT 1 FROM pg_policy
                       WHERE polrelid = 'obs.llm_usage'::regclass AND polname = 'tenant_isolation'
                   ) AS policy
            FROM pg_class WHERE oid = 'obs.llm_usage'::regclass
            """
        ).fetchone()
        assert restored["relrowsecurity"] is True
        assert restored["relforcerowsecurity"] is True
        assert restored["parts"] == 4
        assert restored["policy"] is True
        names = {
            row["relname"]
            for row in admin_conn.execute(
                """
                SELECT c.relname FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs'
                  AND c.relname IN ('idx_lu_trace', 'idx_lu_cfg', 'llm_usage_pkey',
                                    'idx_lu_trace_hold', 'idx_lu_cfg_hold', 'llm_usage_pkey_hold')
                """
            ).fetchall()
        }
        assert names == {"idx_lu_trace", "idx_lu_cfg", "llm_usage_pkey"}

        # 恢复后网关仍能以 llmgw_rw 追加计量。
        with _connect_llmgw(llmgw_dsn) as conn:
            set_tenant(conn, TENANT_A)
            conn.execute(USAGE_INSERT, ("01V207DDDDDDDDDDDDDDDDDDDD", TENANT_A))
            conn.rollback()
    finally:
        _restore_if_parked(admin_conn)


def test_restore_refuses_when_hold_missing(llmgw_dsn):
    with _connect_llmgw(llmgw_dsn) as conn:
        with pytest.raises(psycopg.errors.ObjectNotInPrerequisiteState, match="不存在"):
            conn.execute("SELECT obs.restore_llm_usage_hold()")
        conn.rollback()


def test_ai_rw_writes_trace_span_usage_and_updates_outcome(db):
    with connect_as(db, "ai_rw_dsn") as conn:
        set_tenant(conn, TENANT_A)
        conn.execute(TRACE_INSERT, ("v207-trace-a", TENANT_A))
        conn.execute(SPAN_INSERT, ("v207-span-a", "v207-trace-a", TENANT_A))
        conn.execute(USAGE_INSERT, ("01V207CCCCCCCCCCCCCCCCCCCC", TENANT_A))
        updated = conn.execute(
            """
            UPDATE obs.ai_trace SET outcome = 'ACCEPTED', outcome_at = now()
            WHERE tenant_id = %s AND trace_id = %s
            """,
            (TENANT_A, "v207-trace-a"),
        ).rowcount
        assert updated == 1
        row = conn.execute(
            "SELECT outcome FROM obs.ai_trace WHERE trace_id = %s", ("v207-trace-a",)
        ).fetchone()
        assert row["outcome"] == "ACCEPTED"
        conn.rollback()


def test_ai_rw_cannot_write_other_tenant_or_delete(db):
    with connect_as(db, "ai_rw_dsn") as conn:
        set_tenant(conn, TENANT_A)
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute(TRACE_INSERT, ("v207-trace-b", TENANT_B))
        conn.rollback()
        for statement in (
            "DELETE FROM obs.ai_trace",
            "DELETE FROM obs.ai_span",
            "DELETE FROM obs.llm_usage",
            "UPDATE obs.ai_span SET status = 'OK'",
            "UPDATE obs.llm_usage SET status = 'OK'",
        ):
            set_tenant(conn, TENANT_A)
            with pytest.raises(psycopg.errors.InsufficientPrivilege):
                conn.execute(statement)
            conn.rollback()


@pytest.mark.parametrize(
    "table",
    ["obs.ai_feedback", "obs.online_eval_score", "obs.llm_quota", "obs.model_price"],
)
def test_ai_rw_cannot_read_other_obs_tables(db, table):
    with connect_as(db, "ai_rw_dsn") as conn:
        set_tenant(conn, TENANT_A)
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute(f"SELECT 1 FROM {table} LIMIT 1")
        conn.rollback()


def test_ai_rw_sees_only_current_tenant_traces(db, admin_conn):
    admin_conn.execute(TRACE_INSERT, ("v207-seen-a", TENANT_A))
    admin_conn.execute(TRACE_INSERT, ("v207-seen-b", TENANT_B))
    admin_conn.commit()
    try:
        with connect_as(db, "ai_rw_dsn") as conn:
            set_tenant(conn, TENANT_A)
            rows = conn.execute(
                "SELECT trace_id FROM obs.ai_trace WHERE trace_id LIKE 'v207-seen-%'"
            ).fetchall()
            assert [row["trace_id"].strip() for row in rows] == ["v207-seen-a"]
            conn.rollback()
    finally:
        admin_conn.execute("DELETE FROM obs.ai_trace WHERE trace_id LIKE 'v207-seen-%'")
        admin_conn.commit()


def test_v207_replay_keeps_llmgw_login(db, admin_conn):
    before = admin_conn.execute(
        "SELECT rolcanlogin, rolbypassrls FROM pg_roles WHERE rolname = 'llmgw_rw'"
    ).fetchone()
    completed = _psql_as_admin(db, ["-v", "ON_ERROR_STOP=1", "-f", str(MIGRATION)])
    assert completed.returncode == 0, completed.stderr
    after = admin_conn.execute(
        "SELECT rolcanlogin, rolbypassrls FROM pg_roles WHERE rolname = 'llmgw_rw'"
    ).fetchone()
    assert after == before
    assert after["rolcanlogin"] is True
