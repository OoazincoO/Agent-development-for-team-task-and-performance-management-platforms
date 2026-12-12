"""obs.llm_usage.repair_kind 必须能放下 BUSINESS_RULE（13 个字符）。"""

from __future__ import annotations

from helpers import set_tenant

TENANT_A = 101


def test_repair_kind_business_rule_inserts(admin_conn):
    width = admin_conn.execute(
        """
        SELECT character_maximum_length AS width
        FROM information_schema.columns
        WHERE table_schema = 'obs'
          AND table_name = 'llm_usage'
          AND column_name = 'repair_kind'
        """
    ).fetchone()
    assert width["width"] >= 13
    assert width["width"] == 16

    admin_conn.execute("SET LOCAL ROLE tpm_app")
    set_tenant(admin_conn, TENANT_A)
    admin_conn.execute(
        """
        INSERT INTO obs.llm_usage (
            gateway_request_id, tenant_id, feature, model_requested, logical_model,
            model_config_version, trigger_type, quota_pool, duration_ms, status,
            started_at, repair_retries, repair_kind
        ) VALUES (
            'repairkindbusinessrule01', %s, 'DECOMPOSE', 'requested', 'CHAT',
            1, 'USER', 'MANUAL', 10, 'OK',
            '2026-12-15 00:00:00+08', 1, 'BUSINESS_RULE'
        )
        """,
        (TENANT_A,),
    )
    row = admin_conn.execute(
        """
        SELECT repair_kind
        FROM obs.llm_usage
        WHERE gateway_request_id = 'repairkindbusinessrule01'
        """
    ).fetchone()
    assert row["repair_kind"] == "BUSINESS_RULE"
