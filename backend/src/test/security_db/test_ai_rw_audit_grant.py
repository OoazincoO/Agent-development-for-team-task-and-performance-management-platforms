"""ai_rw 只能通过 audit.append_audit_log 写当前租户的审计，不能碰表，也不能校验链。"""

from __future__ import annotations

import psycopg
import pytest

from helpers import connect_as, set_tenant

GENESIS = "0" * 64


def test_ai_rw_privileges_are_execute_only(admin_conn):
    row = admin_conn.execute(
        """
        SELECT
            has_schema_privilege('ai_rw', 'audit', 'USAGE') AS schema_usage,
            has_schema_privilege('ai_rw', 'audit', 'CREATE') AS schema_create,
            has_table_privilege('ai_rw', 'audit.audit_log', 'SELECT') AS can_select,
            has_table_privilege('ai_rw', 'audit.audit_log', 'INSERT') AS can_insert,
            has_table_privilege('ai_rw', 'audit.audit_log', 'UPDATE') AS can_update,
            has_table_privilege('ai_rw', 'audit.audit_log', 'DELETE') AS can_delete,
            has_table_privilege('ai_rw', 'audit.audit_log', 'TRUNCATE') AS can_truncate,
            has_function_privilege(
                'ai_rw',
                'audit.append_audit_log(bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text)',
                'EXECUTE'
            ) AS can_append,
            has_function_privilege(
                'ai_rw', 'audit.verify_hash_chain(bigint)', 'EXECUTE'
            ) AS can_verify,
            rolbypassrls,
            rolcanlogin
        FROM pg_roles
        WHERE rolname = 'ai_rw'
        """
    ).fetchone()
    assert row["schema_usage"] is True
    assert row["schema_create"] is False
    assert row["can_select"] is False
    assert row["can_insert"] is False
    assert row["can_update"] is False
    assert row["can_delete"] is False
    assert row["can_truncate"] is False
    assert row["can_append"] is True
    assert row["can_verify"] is False
    assert row["rolbypassrls"] is False
    assert row["rolcanlogin"] is False


@pytest.mark.parametrize(
    "statement",
    [
        "SELECT id FROM audit.audit_log",
        "INSERT INTO audit.audit_log (tenant_id, id, action, result) VALUES (520, 1, 'ai.note', 'SUCCESS')",
        "UPDATE audit.audit_log SET action = 'tampered'",
        "DELETE FROM audit.audit_log",
        "SELECT ok FROM audit.verify_hash_chain(520)",
    ],
)
def test_ai_rw_cannot_touch_audit_table_or_verify(db, statement):
    with connect_as(db, "ai_rw_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, 520)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(statement)
            assert exc.value.sqlstate == "42501"


def test_ai_rw_append_writes_only_current_tenant(db):
    with connect_as(db, "ai_rw_dsn") as conn:
        with conn.transaction(force_rollback=True):
            set_tenant(conn, 520)
            with pytest.raises(psycopg.Error) as exc:
                conn.execute(
                    """
                    SELECT tenant_id, prev_hash
                    FROM audit.append_audit_log(
                        p_tenant_id => 521,
                        p_id => 1,
                        p_action => 'ai.note',
                        p_result => 'SUCCESS'
                    )
                    """
                )
            assert exc.value.sqlstate == "42501"
        with conn.transaction(force_rollback=True):
            set_tenant(conn, 520)
            row = conn.execute(
                """
                SELECT tenant_id, id, prev_hash, hash
                FROM audit.append_audit_log(
                    p_tenant_id => 520,
                    p_id => 1,
                    p_action => 'ai.note',
                    p_result => 'SUCCESS',
                    p_agent_id => 'ai-assistant'
                )
                """
            ).fetchone()
            assert row["tenant_id"] == 520
            assert row["id"] == 1
            assert row["prev_hash"] == GENESIS
            assert len(row["hash"]) == 64
