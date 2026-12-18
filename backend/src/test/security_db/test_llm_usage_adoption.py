"""obs.llm_usage 的最终结构由 V204 决定，并能接管网关先建的非分区表。"""

from __future__ import annotations

from pathlib import Path

import psycopg
import pytest
from psycopg import sql
from psycopg.rows import dict_row

from conftest import MIGRATION_DIR, REPO_ROOT, _admin_kwargs, _psql_file
from helpers import set_tenant

GATEWAY_SQL = (
    REPO_ROOT
    / "llm-gateway"
    / "src"
    / "main"
    / "resources"
    / "db"
    / "migration"
    / "V1__llmgw_credential_and_usage.sql"
)
GATEWAY_TEST = (
    REPO_ROOT / "llm-gateway" / "src" / "test" / "java" / "com" / "teamtask" / "llmgw" / "usage" / "MigrationSqlTest.java"
)
ADOPT_DB = "teamtask_gateway_first"
TENANT = 101


def _rid(label: str) -> str:
    return (label + ("0" * 26))[:26]


def _usage_shape(conn: psycopg.Connection) -> dict:
    shape = conn.execute(
        """
        SELECT c.relkind::text AS relkind,
               c.relrowsecurity AS enabled,
               c.relforcerowsecurity AS forced,
               pg_get_userbyid(c.relowner) AS owner
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
        """
    ).fetchone()
    policy = conn.execute(
        """
        SELECT polname,
               pg_get_expr(polqual, polrelid) AS using_expr,
               pg_get_expr(polwithcheck, polrelid) AS check_expr
        FROM pg_policy
        WHERE polrelid = 'obs.llm_usage'::regclass
        """
    ).fetchone()
    child = conn.execute(
        """
        SELECT c.relrowsecurity AS enabled, c.relforcerowsecurity AS forced
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'obs' AND c.relname = 'llm_usage_2026_12'
        """
    ).fetchone()
    width = conn.execute(
        """
        SELECT character_maximum_length AS width
        FROM information_schema.columns
        WHERE table_schema = 'obs' AND table_name = 'llm_usage' AND column_name = 'repair_kind'
        """
    ).fetchone()
    return {"shape": shape, "policy": policy, "child": child, "width": width}


def _assert_final_rls(conn: psycopg.Connection) -> None:
    found = _usage_shape(conn)
    assert found["shape"]["relkind"] == "p"
    assert found["shape"]["enabled"] is True
    assert found["shape"]["forced"] is True
    assert found["shape"]["owner"] == "obs_owner"
    assert found["width"]["width"] == 16
    assert found["policy"]["polname"] == "tenant_isolation"
    assert "app.tenant_id" in found["policy"]["using_expr"]
    assert "app.tenant_id" in found["policy"]["check_expr"]
    assert "missing_ok" not in found["policy"]["using_expr"]
    assert found["child"]["enabled"] is True
    assert found["child"]["forced"] is True
    assert conn.execute("SELECT to_regclass('obs.llm_usage_legacy') AS legacy").fetchone()["legacy"] is None


def test_gateway_v1_on_main_is_not_rewritten():
    sql_text = GATEWAY_SQL.read_text(encoding="utf-8")
    assert "repair_kind          VARCHAR(12)" in sql_text
    test_text = GATEWAY_TEST.read_text(encoding="utf-8")
    assert "VARCHAR(16)" not in test_text


def test_backend_only_real_model_view_excludes_mock_and_replay(admin_conn):
    _assert_final_rls(admin_conn)
    admin_conn.execute("SET LOCAL ROLE tpm_app")
    set_tenant(admin_conn, TENANT)
    rows = [
        (_rid("liveok"), "LIVE", "OK", None, 0.2, None),
        (_rid("recordok"), "RECORD", "OK", None, 0.2, None),
        (_rid("replayok"), "REPLAY", "OK", None, 0, None),
        (_rid("mockok"), "MOCK", "OK", None, 1.5, "BUSINESS_RULE"),
        (_rid("livedeg"), "LIVE", "OK", "QUOTA_100", 0.2, None),
        (_rid("liveerr"), "LIVE", "ERROR", None, 0, None),
    ]
    for request_id, call_mode, status, degrade, cost, repair_kind in rows:
        admin_conn.execute(
            """
            INSERT INTO obs.llm_usage (
                gateway_request_id, tenant_id, feature, model_requested, logical_model,
                model_config_version, call_mode, trigger_type, quota_pool,
                duration_ms, status, started_at, degrade_reason, cost, repair_kind
            ) VALUES (
                %s, %s, 'DECOMPOSE', 'requested', 'CHAT',
                1, %s, 'USER', 'MANUAL',
                10, %s, '2026-12-15 00:00:00+08', %s, %s, %s
            )
            """,
            (request_id, TENANT, call_mode, status, degrade, cost, repair_kind),
        )
    with pytest.raises(psycopg.Error):
        admin_conn.execute(
            """
            INSERT INTO obs.llm_usage (
                gateway_request_id, tenant_id, feature, model_requested, logical_model,
                model_config_version, call_mode, trigger_type, quota_pool,
                duration_ms, status, started_at
            ) VALUES (
                %s, %s, 'DECOMPOSE', 'requested', 'chat',
                1, 'LIVE', 'USER', 'MANUAL',
                10, 'OK', '2026-12-15 00:00:00+08'
            )
            """,
            (_rid("lower"), TENANT),
        )
    admin_conn.rollback()
    admin_conn.execute("SET LOCAL ROLE tpm_app")
    set_tenant(admin_conn, TENANT)
    for request_id, call_mode, status, degrade, cost, repair_kind in rows:
        admin_conn.execute(
            """
            INSERT INTO obs.llm_usage (
                gateway_request_id, tenant_id, feature, model_requested, logical_model,
                model_config_version, call_mode, trigger_type, quota_pool,
                duration_ms, status, started_at, degrade_reason, cost, repair_kind
            ) VALUES (
                %s, %s, 'DECOMPOSE', 'requested', 'CHAT',
                1, %s, 'USER', 'MANUAL',
                10, %s, '2026-12-15 00:00:00+08', %s, %s, %s
            )
            """,
            (request_id, TENANT, call_mode, status, degrade, cost, repair_kind),
        )
    found = {
        row["gateway_request_id"].strip(): row["real_model_ok"]
        for row in admin_conn.execute(
            """
            SELECT gateway_request_id, real_model_ok
            FROM obs.v_llm_real_model_call
            WHERE tenant_id = %s
            """,
            (TENANT,),
        ).fetchall()
    }
    assert found[_rid("liveok")] is True
    assert found[_rid("recordok")] is True
    assert found[_rid("replayok")] is False
    assert found[_rid("mockok")] is False
    assert found[_rid("livedeg")] is False
    assert found[_rid("liveerr")] is False
    stored = admin_conn.execute(
        "SELECT repair_kind FROM obs.llm_usage WHERE gateway_request_id = %s",
        (_rid("mockok"),),
    ).fetchone()
    assert stored["repair_kind"] == "BUSINESS_RULE"


def test_gateway_first_adoption_copies_rows_and_keeps_mock(db):
    del db
    maintenance = psycopg.connect(**_admin_kwargs("postgres"), autocommit=True)
    maintenance.execute(sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(ADOPT_DB)))
    maintenance.execute(sql.SQL("CREATE DATABASE {}").format(sql.Identifier(ADOPT_DB)))
    maintenance.close()
    kwargs = _admin_kwargs(ADOPT_DB)
    try:
        _psql_file(kwargs, GATEWAY_SQL)
        with psycopg.connect(**kwargs, row_factory=dict_row) as conn:
            conn.execute(
                """
                INSERT INTO obs.llm_usage (
                    gateway_request_id, tenant_id, feature, model_requested, logical_model,
                    model_config_version, call_mode, duration_ms, status, started_at,
                    cost, repair_kind
                ) VALUES
                    (%s, %s, 'DECOMPOSE', 'requested', 'chat', 1, 'MOCK', 10, 'OK',
                     '2026-12-02 00:00:00+08', 1.5, 'SCHEMA'),
                    (%s, %s, 'DECOMPOSE', 'requested', 'reasoner', 1, 'LIVE', 10, 'OK',
                     '2026-12-03 00:00:00+08', 0.1, NULL),
                    (%s, %s, 'DECOMPOSE', 'requested', 'rule_template', 1, 'REPLAY', 10, 'OK',
                     '2026-12-04 00:00:00+08', 0, NULL)
                """,
                (
                    _rid("adoptmock"),
                    TENANT,
                    _rid("adoptlive"),
                    TENANT,
                    _rid("adoptreplay"),
                    TENANT,
                ),
            )
            conn.commit()
        for name in (
            "V202__task_state_events.sql",
            "V203__metrics_aggregates.sql",
            "V204__llm_observability.sql",
            "V205__price_band_and_calendar.sql",
        ):
            _psql_file(kwargs, Path(MIGRATION_DIR) / name)
        with psycopg.connect(**kwargs, row_factory=dict_row) as conn:
            _assert_final_rls(conn)
            copied = conn.execute(
                """
                SELECT btrim(u.gateway_request_id) AS gateway_request_id,
                       u.logical_model, u.call_mode, u.repair_kind, u.cost, v.real_model_ok
                FROM obs.llm_usage AS u
                JOIN obs.v_llm_real_model_call AS v
                  ON v.tenant_id = u.tenant_id
                 AND v.gateway_request_id = u.gateway_request_id
                 AND v.started_at = u.started_at
                ORDER BY u.started_at
                """
            ).fetchall()
            assert len(copied) == 3
            by_id = {row["gateway_request_id"]: row for row in copied}
            mock = by_id[_rid("adoptmock")]
            assert mock["logical_model"] == "CHAT"
            assert mock["call_mode"] == "MOCK"
            assert mock["repair_kind"] == "SCHEMA"
            assert float(mock["cost"]) == 1.5
            assert mock["real_model_ok"] is False
            live = by_id[_rid("adoptlive")]
            assert live["logical_model"] == "REASONER"
            assert live["call_mode"] == "LIVE"
            assert live["real_model_ok"] is True
            replay = by_id[_rid("adoptreplay")]
            assert replay["logical_model"] == "RULE_TEMPLATE"
            assert replay["call_mode"] == "REPLAY"
            assert replay["real_model_ok"] is False
            conn.execute("SET ROLE tpm_app")
            conn.execute("SELECT set_config('app.tenant_id', '101', false)")
            conn.execute(
                """
                INSERT INTO obs.llm_usage (
                    gateway_request_id, tenant_id, feature, model_requested, logical_model,
                    model_config_version, call_mode, trigger_type, quota_pool,
                    duration_ms, status, started_at, repair_kind
                ) VALUES (
                    %s, %s, 'DECOMPOSE', 'requested', 'CHAT',
                    1, 'LIVE', 'USER', 'MANUAL',
                    10, 'OK', '2026-12-16 00:00:00+08', 'BUSINESS_RULE'
                )
                """,
                (_rid("adoptrule"), TENANT),
            )
            stored = conn.execute(
                """
                SELECT u.repair_kind, v.real_model_ok
                FROM obs.llm_usage AS u
                JOIN obs.v_llm_real_model_call AS v
                  ON v.tenant_id = u.tenant_id
                 AND v.gateway_request_id = u.gateway_request_id
                 AND v.started_at = u.started_at
                WHERE u.gateway_request_id = %s
                """,
                (_rid("adoptrule"),),
            ).fetchone()
            assert stored["repair_kind"] == "BUSINESS_RULE"
            assert stored["real_model_ok"] is True
            conn.commit()
    finally:
        maintenance = psycopg.connect(**_admin_kwargs("postgres"), autocommit=True)
        maintenance.execute(sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(ADOPT_DB)))
        maintenance.close()
