"""SEC-32 审计只追加与哈希链，SEC-04 审计字段。"""

from __future__ import annotations

import threading
import time

import psycopg
import pytest
from psycopg.rows import dict_row

from helpers import connect_as, set_tenant

GENESIS = "0" * 64


def _append(conn, tenant_id: int, row_id: int, action: str, **fields):
    set_tenant(conn, tenant_id)
    return conn.execute(
        """
        SELECT id, tenant_id, prev_hash, hash, actor_user_id, agent_id, action,
               resource_type, resource_id, result, trace_id, request_id,
               confirmed_by, data_scope, user_agent
        FROM audit.append_audit_log(
            p_tenant_id => %(tenant_id)s,
            p_id => %(row_id)s,
            p_action => %(action)s,
            p_actor_user_id => %(actor_user_id)s,
            p_agent_id => %(agent_id)s,
            p_resource_type => %(resource_type)s,
            p_resource_id => %(resource_id)s,
            p_result => %(result)s,
            p_detail => %(detail)s::jsonb,
            p_ip => %(ip)s::inet,
            p_trace_id => %(trace_id)s,
            p_request_id => %(request_id)s,
            p_confirmed_by => %(confirmed_by)s,
            p_data_scope => %(data_scope)s,
            p_user_agent => %(user_agent)s
        )
        """,
        {
            "tenant_id": tenant_id,
            "row_id": row_id,
            "action": action,
            "actor_user_id": fields.get("actor_user_id", 7),
            "agent_id": fields.get("agent_id", "ai-assistant"),
            "resource_type": fields.get("resource_type", "task"),
            "resource_id": fields.get("resource_id", "55"),
            "result": fields.get("result", "SUCCESS"),
            "detail": fields.get("detail", '{"field":"status"}'),
            "ip": fields.get("ip", "127.0.0.1"),
            "trace_id": fields.get("trace_id", "trace-1"),
            "request_id": fields.get("request_id", "req-1"),
            "confirmed_by": fields.get("confirmed_by", 8),
            "data_scope": fields.get("data_scope", "SELF"),
            "user_agent": fields.get("user_agent", "pytest"),
        },
    ).fetchone()


def test_sec04_audit_log_has_required_columns(admin_conn):
    rows = admin_conn.execute(
        """
        SELECT column_name
        FROM information_schema.columns
        WHERE table_schema = 'audit' AND table_name = 'audit_log'
        """
    ).fetchall()
    columns = {row["column_name"] for row in rows}
    assert {
        "tenant_id",
        "id",
        "actor_user_id",
        "agent_id",
        "action",
        "resource_type",
        "resource_id",
        "result",
        "detail",
        "ip",
        "trace_id",
        "request_id",
        "confirmed_by",
        "data_scope",
        "user_agent",
        "prev_hash",
        "hash",
        "created_at",
    } <= columns


def test_sec04_append_stores_actor_delegate_and_confirmation(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            row = _append(
                conn,
                401,
                1,
                "task.update",
                actor_user_id=11,
                agent_id="ai-assistant",
                confirmed_by=12,
                data_scope="DEPT_AND_SUB",
                trace_id="trace-401",
                request_id="req-401",
                result="SUCCESS",
            )
            assert row["actor_user_id"] == 11
            assert row["agent_id"] == "ai-assistant"
            assert row["confirmed_by"] == 12
            assert row["data_scope"] == "DEPT_AND_SUB"
            assert row["trace_id"] == "trace-401"
            assert row["request_id"] == "req-401"
            assert row["result"] == "SUCCESS"
            assert row["prev_hash"] == GENESIS
            assert len(row["hash"]) == 64


def test_sec32_direct_insert_and_function_share_one_chain(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            first = _append(conn, 402, 1, "task.create", agent_id=None)
            set_tenant(conn, 402)
            second = conn.execute(
                """
                INSERT INTO audit.audit_log (tenant_id, id, action, actor_user_id, result)
                VALUES (402, 2, 'task.assign', 11, 'SUCCESS')
                RETURNING id, prev_hash, hash
                """
            ).fetchone()
            third = _append(conn, 402, 3, "task.close")
            assert first["prev_hash"] == GENESIS
            assert second["prev_hash"] == first["hash"]
            assert third["prev_hash"] == second["hash"]
            assert first["id"] < second["id"] < third["id"]
    with connect_as(db, "admin_dsn") as admin:
        with admin.transaction(force_rollback=True):
            # 上面的写入已回滚。这里重新写一条再校验，避免依赖应用角色的执行权限。
            admin.execute("SET LOCAL app.tenant_id = '403'")
            admin.execute(
                """
                SELECT audit.append_audit_log(
                    p_tenant_id => 403, p_id => 1, p_action => 'task.create', p_result => 'SUCCESS'
                )
                """
            )
            admin.execute(
                """
                INSERT INTO audit.audit_log (tenant_id, id, action, result)
                VALUES (403, 2, 'task.assign', 'SUCCESS')
                """
            )
            result = admin.execute(
                "SELECT checked_rows, ok, reason FROM audit.verify_hash_chain(403)"
            ).fetchone()
            assert result["checked_rows"] == 2
            assert result["ok"] is True
            assert result["reason"] is None


def test_sec32_app_cannot_verify_other_tenants(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, 404)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT ok FROM audit.verify_hash_chain(404)")
            assert exc.value.sqlstate == "42501"


@pytest.mark.parametrize(
    ("dsn_name", "statement"),
    [
        ("app_dsn", "UPDATE audit.audit_log SET action = 'tampered'"),
        ("app_dsn", "DELETE FROM audit.audit_log"),
        ("app_dsn", "TRUNCATE audit.audit_log"),
        ("obs_dsn", "UPDATE audit.audit_log SET action = 'tampered'"),
        ("obs_dsn", "DELETE FROM audit.audit_log"),
        ("obs_dsn", "TRUNCATE audit.audit_log"),
        ("ai_dsn", "UPDATE audit.audit_log SET action = 'tampered'"),
        ("ai_dsn", "DELETE FROM audit.audit_log"),
        ("ai_dsn", "TRUNCATE audit.audit_log"),
        ("ai_dsn", "INSERT INTO audit.audit_log (tenant_id, action) VALUES (405, 'nope')"),
    ],
)
def test_sec32_business_roles_cannot_mutate_audit_log(db, dsn_name, statement):
    with connect_as(db, dsn_name) as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, 405)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(statement)
            assert exc.value.sqlstate == "42501"


@pytest.mark.parametrize(
    ("dsn_name", "statement"),
    [
        ("audit_dsn", "UPDATE audit.audit_log SET action = 'tampered' WHERE tenant_id = 406"),
        ("audit_dsn", "DELETE FROM audit.audit_log WHERE tenant_id = 406"),
        ("audit_dsn", "TRUNCATE audit.audit_log"),
        ("admin_dsn", "UPDATE audit.audit_log SET action = 'tampered' WHERE tenant_id = 406"),
        ("admin_dsn", "DELETE FROM audit.audit_log WHERE tenant_id = 406"),
        ("admin_dsn", "TRUNCATE audit.audit_log"),
    ],
)
def test_sec32_owner_and_superuser_cannot_mutate_without_disabling_trigger(db, dsn_name, statement):
    with connect_as(db, dsn_name) as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, 406)
            if "TRUNCATE" not in statement:
                conn.execute(
                    "INSERT INTO audit.audit_log (tenant_id, id, action, result) VALUES (406, 1, 'seed', 'SUCCESS')"
                )
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(statement)
            assert "append-only" in str(exc.value)


def test_sec32_app_cannot_disable_audit_trigger(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("ALTER TABLE audit.audit_log DISABLE TRIGGER USER")
            assert exc.value.sqlstate == "42501"


def test_sec32_hash_chain_detects_tamper_and_gap(db):
    with connect_as(db, "admin_dsn") as admin:
        with admin.transaction(force_rollback=True):
            for row_id, action in enumerate(("one", "two", "three"), start=1):
                admin.execute("SET LOCAL app.tenant_id = '407'")
                admin.execute(
                    """
                    SELECT audit.append_audit_log(
                        p_tenant_id => 407, p_id => %s, p_action => %s, p_result => 'SUCCESS'
                    )
                    """,
                    (row_id, action),
                )
            intact = admin.execute(
                "SELECT ok, checked_rows FROM audit.verify_hash_chain(407)"
            ).fetchone()
            assert intact["ok"] is True
            assert intact["checked_rows"] == 3

            admin.execute("ALTER TABLE audit.audit_log DISABLE TRIGGER USER")
            admin.execute(
                "UPDATE audit.audit_log SET detail = '{\"tampered\":true}'::jsonb WHERE tenant_id = 407 AND action = 'two'"
            )
            tampered = admin.execute(
                "SELECT ok, reason, broken_at_id FROM audit.verify_hash_chain(407)"
            ).fetchone()
            assert tampered["ok"] is False
            assert tampered["reason"] == "hash mismatch (row tampered)"
            assert tampered["broken_at_id"] is not None

            admin.execute(
                "UPDATE audit.audit_log SET detail = '{}'::jsonb WHERE tenant_id = 407 AND action = 'two'"
            )
            admin.execute("DELETE FROM audit.audit_log WHERE tenant_id = 407 AND action = 'two'")
            gap = admin.execute(
                "SELECT ok, reason FROM audit.verify_hash_chain(407)"
            ).fetchone()
            assert gap["ok"] is False
            assert gap["reason"] == "prev_hash mismatch (fork or gap)"


def test_sec32_tenant_chains_do_not_cross(db):
    with connect_as(db, "app_dsn") as conn:
        with conn.transaction(force_rollback=True):
            first_a = _append(conn, 408, 1, "a1")
            first_b = _append(conn, 409, 1, "b1")
            second_a = _append(conn, 408, 2, "a2")
            assert first_a["prev_hash"] == GENESIS
            assert first_b["prev_hash"] == GENESIS
            assert second_a["prev_hash"] == first_a["hash"]
            assert second_a["prev_hash"] != first_b["hash"]


def test_sec32_obs_can_append_but_not_select(db):
    with connect_as(db, "obs_dsn") as conn:
        with conn.transaction(force_rollback=True):
            row = _append(conn, 410, 1, "ops.note", agent_id=None, data_scope="ALL")
            assert row["prev_hash"] == GENESIS
            with pytest.raises(psycopg.Error) as exc:
                conn.execute("SELECT id FROM audit.audit_log")
            # 失败会中止当前事务；断言放在抛错之后、不再继续查询。
            assert exc.value.sqlstate == "42501"


def _advisory_waiters(dsn: str) -> int:
    with psycopg.connect(dsn) as conn:
        row = conn.execute(
            """
            SELECT count(*) AS n
            FROM pg_locks
            WHERE locktype = 'advisory' AND NOT granted
            """
        ).fetchone()
    return int(row[0])


def test_sec32_same_tenant_append_is_serialized(db):
    ready = threading.Event()
    release = threading.Event()
    errors: list[BaseException] = []
    waited = threading.Event()

    def holder():
        conn = psycopg.connect(db["app_dsn"])
        try:
            conn.execute("BEGIN")
            conn.execute("SET LOCAL app.tenant_id = '701'")
            conn.execute(
                """
                SELECT audit.append_audit_log(
                    p_tenant_id => 701,
                    p_id => 1,
                    p_action => 'lock.hold',
                    p_result => 'SUCCESS'
                )
                """
            )
            ready.set()
            if not release.wait(timeout=10):
                raise TimeoutError("holder was not released")
            conn.commit()
        except BaseException as exc:
            errors.append(exc)
            conn.rollback()
            ready.set()
        finally:
            conn.close()

    def waiter_fn():
        conn = psycopg.connect(db["app_dsn"], row_factory=dict_row)
        try:
            conn.execute("BEGIN")
            conn.execute("SET LOCAL statement_timeout = '8s'")
            conn.execute("SET LOCAL app.tenant_id = '701'")
            conn.execute(
                """
                SELECT prev_hash, hash
                FROM audit.append_audit_log(
                    p_tenant_id => 701,
                    p_id => 2,
                    p_action => 'lock.wait',
                    p_result => 'SUCCESS'
                )
                """
            )
            conn.commit()
            waited.set()
        except BaseException as exc:
            errors.append(exc)
            conn.rollback()
        finally:
            conn.close()

    holder_thread = threading.Thread(target=holder)
    holder_thread.start()
    assert ready.wait(timeout=10)
    if errors:
        release.set()
        holder_thread.join(timeout=5)
        raise errors[0]

    waiter_thread = threading.Thread(target=waiter_fn)
    waiter_thread.start()
    deadline = time.monotonic() + 5
    blocked = False
    while time.monotonic() < deadline:
        if _advisory_waiters(db["admin_dsn"]) >= 1:
            blocked = True
            break
        time.sleep(0.05)
    release.set()
    waiter_thread.join(timeout=10)
    holder_thread.join(timeout=10)

    assert not errors
    assert blocked
    assert waited.is_set()
    with connect_as(db, "admin_dsn") as admin:
        chain = admin.execute(
            """
            SELECT id, prev_hash, hash, action
            FROM audit.audit_log
            WHERE tenant_id = 701
            ORDER BY id
            """
        ).fetchall()
        verified = admin.execute(
            "SELECT checked_rows, ok, reason FROM audit.verify_hash_chain(701)"
        ).fetchone()
    assert [item["action"] for item in chain] == ["lock.hold", "lock.wait"]
    assert chain[0]["prev_hash"] == GENESIS
    assert chain[1]["prev_hash"] == chain[0]["hash"]
    assert verified["ok"] is True
    assert verified["checked_rows"] == 2


def test_sec32_concurrent_appends_do_not_fork(db):
    tenant_id = 702
    writers = 4
    per_writer = 12
    errors: list[BaseException] = []

    def worker(index: int) -> None:
        conn = psycopg.connect(db["app_dsn"])
        try:
            conn.autocommit = True
            conn.execute("SET lock_timeout = '8s'")
            conn.execute("SET statement_timeout = '20s'")
            conn.autocommit = False
            for step in range(per_writer):
                with conn.transaction():
                    conn.execute(f"SET LOCAL app.tenant_id = '{tenant_id}'")
                    conn.execute(
                        """
                        SELECT audit.append_audit_log(
                            p_tenant_id => %s,
                            p_id => %s,
                            p_action => %s,
                            p_resource_id => %s,
                            p_result => 'SUCCESS'
                        )
                        """,
                        (tenant_id, index * 1000 + step + 1, f"worker-{index}", str(step)),
                    )
        except BaseException as exc:
            errors.append(exc)
        finally:
            conn.close()

    threads = [threading.Thread(target=worker, args=(index,)) for index in range(writers)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=30)
    assert not errors

    with connect_as(db, "admin_dsn") as admin:
        verified = admin.execute(
            "SELECT checked_rows, ok, reason, broken_at_id FROM audit.verify_hash_chain(%s)",
            (tenant_id,),
        ).fetchone()
        dupes = admin.execute(
            """
            SELECT prev_hash, count(*) AS n
            FROM audit.audit_log
            WHERE tenant_id = %s
            GROUP BY prev_hash
            HAVING count(*) > 1
            """,
            (tenant_id,),
        ).fetchall()
        head = admin.execute(
            """
            SELECT count(*) AS n
            FROM audit.audit_log
            WHERE tenant_id = %s AND prev_hash = %s
            """,
            (tenant_id, GENESIS),
        ).fetchone()
    assert verified["ok"] is True
    assert verified["checked_rows"] == writers * per_writer
    assert verified["reason"] is None
    assert dupes == []
    assert head["n"] == 1
