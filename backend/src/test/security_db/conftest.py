"""在独立数据库上按 Flyway 顺序执行 V900 起的迁移，并建立仅测试使用的登录角色。"""

from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import os
import secrets
import subprocess
from collections.abc import Iterator

import psycopg
import pytest
from psycopg import sql
from psycopg.rows import dict_row

MIGRATION_DIR = (
    Path(__file__).resolve().parents[2] / "main" / "resources" / "db" / "migration"
)
TEST_DB = os.environ.get("SECURITY_TEST_DB", "teamtask_security")
LOGIN_ROLES = {
    "app": "sec_app",
    "ai": "sec_ai",
    "obs": "sec_obs",
    "audit": "sec_audit",
}
GROUP_FOR_LOGIN = {
    "app": "app_rw",
    "ai": "ai_ro",
    "obs": "obs_ops",
    "audit": "audit_owner",
}
GROUP_ROLES = tuple(GROUP_FOR_LOGIN.values())


def _admin_kwargs(dbname: str) -> dict[str, object]:
    return {
        "host": os.environ.get("PGHOST", "localhost"),
        "port": int(os.environ.get("PGPORT", "5432")),
        "user": os.environ.get("PGUSER", "postgres"),
        "password": os.environ.get("PGPASSWORD", "local-demo-only"),
        "dbname": dbname,
        "connect_timeout": 10,
    }


def _apply_migrations(admin_kwargs: dict[str, object]) -> None:
    """用 psql 按文件执行，避免驱动把 format() 的 %I 当成占位符。"""
    files = sorted(MIGRATION_DIR.glob("V*.sql"))
    if not files:
        raise RuntimeError(f"no migrations in {MIGRATION_DIR}")
    env = os.environ.copy()
    env["PGPASSWORD"] = str(admin_kwargs["password"])
    for path in files:
        completed = subprocess.run(
            [
                "psql",
                "-v",
                "ON_ERROR_STOP=1",
                "-X",
                "-q",
                "-h",
                str(admin_kwargs["host"]),
                "-p",
                str(admin_kwargs["port"]),
                "-U",
                str(admin_kwargs["user"]),
                "-d",
                str(admin_kwargs["dbname"]),
                "-f",
                str(path),
            ],
            check=False,
            env=env,
            capture_output=True,
            text=True,
        )
        if completed.returncode != 0:
            raise RuntimeError(
                f"psql failed on {path.name}\n{completed.stdout}\n{completed.stderr}"
            )


def _drop_roles(conn: psycopg.Connection) -> None:
    for role in list(LOGIN_ROLES.values()) + list(GROUP_ROLES):
        conn.execute(sql.SQL("DROP ROLE IF EXISTS {}").format(sql.Identifier(role)))


@pytest.fixture(scope="session")
def db() -> Iterator[dict[str, str]]:
    maintenance = psycopg.connect(**_admin_kwargs(os.environ.get("PGADMIN_DATABASE", "postgres")), autocommit=True)
    try:
        maintenance.execute(sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(TEST_DB)))
        _drop_roles(maintenance)
        maintenance.execute(sql.SQL("CREATE DATABASE {}").format(sql.Identifier(TEST_DB)))
    finally:
        maintenance.close()

    admin = psycopg.connect(**_admin_kwargs(TEST_DB))
    passwords = {name: secrets.token_urlsafe(24) for name in LOGIN_ROLES}
    try:
        _apply_migrations(_admin_kwargs(TEST_DB))
        for key, role in LOGIN_ROLES.items():
            admin.execute(
                sql.SQL("CREATE ROLE {} LOGIN INHERIT PASSWORD {} IN ROLE {}").format(
                    sql.Identifier(role),
                    sql.Literal(passwords[key]),
                    sql.Identifier(GROUP_FOR_LOGIN[key]),
                )
            )
        admin.execute(
            sql.SQL("GRANT CONNECT ON DATABASE {} TO {}, {}, {}, {}").format(
                sql.Identifier(TEST_DB),
                *[sql.Identifier(role) for role in LOGIN_ROLES.values()],
            )
        )
        admin.execute(
            """
            INSERT INTO biz.tenant (id, name, status) VALUES
                (101, 'tenant-a', 1),
                (102, 'tenant-b', 1);
            INSERT INTO biz.task (tenant_id, id, title, status) VALUES
                (101, 1, 'task-a', 'TODO'),
                (102, 2, 'task-b', 'TODO');
            """
        )
        admin.commit()
    except Exception:
        admin.close()
        maintenance = psycopg.connect(**_admin_kwargs(os.environ.get("PGADMIN_DATABASE", "postgres")), autocommit=True)
        try:
            maintenance.execute(sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(TEST_DB)))
            _drop_roles(maintenance)
        finally:
            maintenance.close()
        raise

    admin.close()

    def dsn_for(user: str, password: str) -> str:
        return psycopg.conninfo.make_conninfo(
            host=os.environ.get("PGHOST", "localhost"),
            port=int(os.environ.get("PGPORT", "5432")),
            dbname=TEST_DB,
            user=user,
            password=password,
        )

    info = {
        "admin_dsn": psycopg.conninfo.make_conninfo(**_admin_kwargs(TEST_DB)),
        "app_dsn": dsn_for(LOGIN_ROLES["app"], passwords["app"]),
        "ai_dsn": dsn_for(LOGIN_ROLES["ai"], passwords["ai"]),
        "obs_dsn": dsn_for(LOGIN_ROLES["obs"], passwords["obs"]),
        "audit_dsn": dsn_for(LOGIN_ROLES["audit"], passwords["audit"]),
    }
    try:
        yield info
    finally:
        maintenance = psycopg.connect(**_admin_kwargs(os.environ.get("PGADMIN_DATABASE", "postgres")), autocommit=True)
        try:
            maintenance.execute(sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(TEST_DB)))
            _drop_roles(maintenance)
        finally:
            maintenance.close()


@pytest.fixture
def admin_conn(db: dict[str, str]) -> Iterator[psycopg.Connection]:
    conn = psycopg.connect(db["admin_dsn"], row_factory=dict_row)
    try:
        yield conn
    finally:
        conn.rollback()
        conn.close()

