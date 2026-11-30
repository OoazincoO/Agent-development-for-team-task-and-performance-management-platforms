"""测试连接辅助。登录口令只存在于进程内存，不写入迁移。"""

from __future__ import annotations

import psycopg
from psycopg.rows import dict_row


def connect_as(db: dict[str, str], name: str) -> psycopg.Connection:
    return psycopg.connect(db[name], row_factory=dict_row)


def set_tenant(conn: psycopg.Connection, tenant_id: int) -> None:
    conn.execute(f"SET LOCAL app.tenant_id = '{int(tenant_id)}'")
