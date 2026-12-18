"""SEC-21：迁移目录里带 tenant_id 的表必须启用并强制 RLS，且策略不带 missing_ok。"""

from __future__ import annotations

import os
import re
import subprocess
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
MIGRATION_DIR = (
    REPO_ROOT / "backend" / "app" / "src" / "main" / "resources" / "db" / "migration"
)
FOUNDATION_REF = (
    "origin/feat/backend-foundation:"
    "backend/app/src/main/resources/db/migration/V1__tenant_org_user.sql"
)

_ONE_ARG_SETTING = re.compile(
    r"current_setting\(\s*'{1,2}app\.tenant_id'{1,2}\s*\)",
    re.IGNORECASE,
)
_TWO_ARG_SETTING = re.compile(
    r"current_setting\(\s*'{1,2}app\.tenant_id'{1,2}\s*,",
    re.IGNORECASE,
)
_APPLY_CALL = re.compile(
    r"\bbiz\.apply_tenant_rls\(\s*'([A-Za-z_][A-Za-z0-9_]*)'\s*,\s*'([A-Za-z_][A-Za-z0-9_]*)'\s*\)",
    re.IGNORECASE,
)
_OBS_APPLY_ONE = re.compile(
    r"\bobs\.apply_tenant_rls\(\s*'([A-Za-z_][A-Za-z0-9_]*)\.([A-Za-z_][A-Za-z0-9_]*)'\s*\)",
    re.IGNORECASE,
)
_OBS_APPLY_TREE = re.compile(
    r"\bobs\.apply_tenant_rls_tree\(\s*'([A-Za-z_][A-Za-z0-9_]*)\.([A-Za-z_][A-Za-z0-9_]*)'\s*\)",
    re.IGNORECASE,
)
_PARTITION_OF = re.compile(r"\s*PARTITION\s+OF\b", re.IGNORECASE)
_PASSWORD = re.compile(r"\bPASSWORD\b", re.IGNORECASE)
_DOLLAR = re.compile(r"\$[A-Za-z0-9_]*\$")


def foundation_sql() -> str:
    override = os.environ.get("FOUNDATION_MIGRATION")
    if override:
        return Path(override).read_text(encoding="utf-8")
    local = MIGRATION_DIR / "V1__tenant_org_user.sql"
    if local.is_file():
        return local.read_text(encoding="utf-8")
    completed = subprocess.run(
        ["git", "show", FOUNDATION_REF],
        cwd=REPO_ROOT,
        check=False,
        capture_output=True,
        text=True,
    )
    if completed.returncode != 0:
        raise RuntimeError(
            "cannot read PR #7 migration; fetch origin/feat/backend-foundation\n"
            + completed.stderr
        )
    return completed.stdout


def migration_sql(directory: Path | None = None) -> str:
    root = directory or MIGRATION_DIR
    files = sorted(root.glob("V*.sql"))
    parts = ["-- V1 foundation\n", foundation_sql(), "\n"]
    for path in files:
        if path.name == "V1__tenant_org_user.sql":
            continue
        parts.append(f"-- {path.name}\n")
        parts.append(path.read_text(encoding="utf-8"))
        parts.append("\n")
    return "".join(parts)


def _tables_covered_by_rls_loop(sql: str) -> set[tuple[str, str]]:
    """底座用一个 ARRAY 循环给多张表套同一条 FORCE RLS 策略。"""
    covered: set[tuple[str, str]] = set()
    for match in re.finditer(r"ARRAY\s*\[(.*?)\]", sql, re.IGNORECASE | re.DOTALL):
        window = sql[match.end() : match.end() + 2000]
        upper = window.upper()
        if "ENABLE ROW LEVEL SECURITY" not in upper or "FORCE ROW LEVEL SECURITY" not in upper:
            continue
        if _ONE_ARG_SETTING.search(window) is None or _TWO_ARG_SETTING.search(window) is not None:
            continue
        for name in re.finditer(
            r"'([A-Za-z_][A-Za-z0-9_]*)\.([A-Za-z_][A-Za-z0-9_]*)'",
            match.group(1),
        ):
            covered.add((name.group(1), name.group(2)))
    return covered


def strip_sql_comments(sql: str) -> str:
    """去掉 -- 与 /* */ 注释，保留字符串和美元引用。"""
    out: list[str] = []
    i = 0
    n = len(sql)
    while i < n:
        if sql.startswith("--", i):
            newline = sql.find("\n", i)
            if newline < 0:
                break
            out.append("\n")
            i = newline
            continue
        if sql.startswith("/*", i):
            end = sql.find("*/", i + 2)
            if end < 0:
                break
            out.append(" ")
            i = end + 2
            continue
        if sql[i] == "'":
            out.append("'")
            i += 1
            while i < n:
                out.append(sql[i])
                if sql[i] == "'":
                    if i + 1 < n and sql[i + 1] == "'":
                        out.append(sql[i + 1])
                        i += 2
                        continue
                    i += 1
                    break
                i += 1
            continue
        match = _DOLLAR.match(sql, i)
        if match:
            tag = match.group(0)
            end = sql.find(tag, i + len(tag))
            if end < 0:
                out.append(sql[i:])
                break
            end += len(tag)
            out.append(sql[i:end])
            i = end
            continue
        out.append(sql[i])
        i += 1
    return "".join(out)


def _mask_dollar_bodies(sql: str) -> str:
    out: list[str] = []
    i = 0
    n = len(sql)
    while i < n:
        match = _DOLLAR.match(sql, i)
        if not match:
            out.append(sql[i])
            i += 1
            continue
        tag = match.group(0)
        end = sql.find(tag, i + len(tag))
        if end < 0:
            out.append(sql[i:])
            break
        end += len(tag)
        out.append(" " * (end - i))
        i = end
    return "".join(out)


def _function_body(sql: str, qualified_name: str) -> str | None:
    pattern = re.compile(
        rf"CREATE\s+(?:OR\s+REPLACE\s+)?FUNCTION\s+{qualified_name}\b.*?AS\s+(\$[A-Za-z0-9_]*\$)",
        re.IGNORECASE | re.DOTALL,
    )
    match = pattern.search(sql)
    if not match:
        return None
    tag = match.group(1)
    start = match.end()
    end = sql.find(tag, start)
    if end < 0:
        return None
    return sql[start:end]


def _template_is_valid(body: str | None) -> bool:
    if not body:
        return False
    required = (
        "ENABLE ROW LEVEL SECURITY",
        "FORCE ROW LEVEL SECURITY",
        "CREATE POLICY",
    )
    upper = body.upper()
    if any(token not in upper for token in required):
        return False
    return _ONE_ARG_SETTING.search(body) is not None and _TWO_ARG_SETTING.search(body) is None


def _create_tables(sql: str) -> list[tuple[str, str, str, bool]]:
    """返回 (schema, table, body, qualified)。未写 schema 时 schema 为空。"""
    found: list[tuple[str, str, str, bool]] = []
    pattern = re.compile(r"CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?", re.IGNORECASE)
    for match in pattern.finditer(sql):
        rest = sql[match.end() :]
        name = re.match(
            r'(?:"([^"]+)"|([A-Za-z_][A-Za-z0-9_]*))(?:\s*\.\s*(?:"([^"]+)"|([A-Za-z_][A-Za-z0-9_]*)))?',
            rest,
        )
        if not name:
            continue
        if name.group(3) or name.group(4):
            schema = name.group(1) or name.group(2) or ""
            table = name.group(3) or name.group(4) or ""
            qualified = True
        else:
            schema = ""
            table = name.group(1) or name.group(2) or ""
            qualified = False
        # 分区子表没有自己的列清单。RLS 由父表的 apply_tenant_rls_tree 套到子表，
        # 不能把 FOR VALUES 的括号当成列定义，否则会误报。
        if _PARTITION_OF.match(rest[name.end() :]):
            continue
        paren = rest.find("(", name.end())
        if paren < 0:
            continue
        depth = 0
        body_end = None
        for index, char in enumerate(rest[paren:], paren):
            if char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
                if depth == 0:
                    body_end = index
                    break
        if body_end is None:
            continue
        body = rest[paren + 1 : body_end]
        found.append((schema, table, body, qualified))
    return found


def _has_column(body: str, column: str) -> bool:
    return re.search(rf"\b{re.escape(column)}\b", body, re.IGNORECASE) is not None


def _explicit_rls(sql: str, schema: str, table: str) -> tuple[bool, bool, bool]:
    prefix = rf"(?:\"{re.escape(schema)}\"|{re.escape(schema)})\s*\.\s*(?:\"{re.escape(table)}\"|{re.escape(table)})\b"
    enable = re.search(
        rf"ALTER\s+TABLE\s+(?:IF\s+EXISTS\s+)?{prefix}\s+ENABLE\s+ROW\s+LEVEL\s+SECURITY",
        sql,
        re.IGNORECASE,
    )
    force = re.search(
        rf"ALTER\s+TABLE\s+(?:IF\s+EXISTS\s+)?{prefix}\s+FORCE\s+ROW\s+LEVEL\s+SECURITY",
        sql,
        re.IGNORECASE,
    )
    policy = re.search(
        rf"CREATE\s+POLICY\s+[A-Za-z_][A-Za-z0-9_]*\s+ON\s+{prefix}(.*?);",
        sql,
        re.IGNORECASE | re.DOTALL,
    )
    policy_ok = False
    if policy:
        body = policy.group(1)
        policy_ok = _ONE_ARG_SETTING.search(body) is not None and _TWO_ARG_SETTING.search(body) is None
    return enable is not None, force is not None, policy_ok


def check_sql(sql: str) -> list[str]:
    errors: list[str] = []
    stripped = strip_sql_comments(sql)
    if _PASSWORD.search(stripped):
        errors.append("SEC-31: migration SQL contains PASSWORD")
    if "${" in stripped:
        errors.append("SEC-21: migration SQL contains ${...} interpolation")
    if _TWO_ARG_SETTING.search(stripped):
        errors.append(
            "SEC-21: current_setting('app.tenant_id') must not pass missing_ok"
        )

    template = _function_body(stripped, r"biz\.apply_tenant_rls")
    template_ok = _template_is_valid(template)
    if template is not None and not template_ok:
        errors.append("SEC-21: biz.apply_tenant_rls does not enable FORCE RLS with a strict tenant setting")

    obs_template = _function_body(stripped, r"obs\.apply_tenant_rls")
    obs_template_ok = _template_is_valid(obs_template)
    if obs_template is not None and not obs_template_ok:
        errors.append(
            "SEC-21: obs.apply_tenant_rls does not enable FORCE RLS with a strict tenant setting"
        )
    tree_body = _function_body(stripped, r"obs\.apply_tenant_rls_tree")
    tree_ok = (
        obs_template_ok
        and tree_body is not None
        and re.search(r"\bobs\.apply_tenant_rls\s*\(", tree_body, re.IGNORECASE) is not None
        and "pg_inherits" in tree_body.lower()
    )
    obs_covered: set[tuple[str, str]] = set()
    if obs_template_ok:
        obs_covered.update(_OBS_APPLY_ONE.findall(stripped))
    if tree_ok:
        obs_covered.update(_OBS_APPLY_TREE.findall(stripped))

    applied = {(schema, table) for schema, table in _APPLY_CALL.findall(stripped)}
    loop_covered = _tables_covered_by_rls_loop(stripped)
    visible_sql = _mask_dollar_bodies(stripped)
    for schema, table, body, qualified in _create_tables(visible_sql):
        if not _has_column(body, "tenant_id"):
            continue
        display = f"{schema}.{table}" if qualified else table
        if not qualified:
            errors.append(f"SEC-21: {display} has tenant_id but is not schema-qualified")
            continue
        # 跨租户费用表故意带 tenant_id 但不启用 RLS，只靠授权。
        # 出现 dept_id、user_id 或 feature 就不再豁免，回到普通租户表规则。
        if (
            (schema, table) == ("obs", "ops_cost_daily")
            and not _has_column(body, "dept_id")
            and not _has_column(body, "user_id")
            and not _has_column(body, "feature")
        ):
            continue
        enable, force, policy_ok = _explicit_rls(stripped, schema, table)
        covered = (
            (template_ok and (schema, table) in applied)
            or (schema, table) in loop_covered
            or (schema, table) in obs_covered
        )
        if not (enable or covered):
            errors.append(f"SEC-21: {display} is missing ENABLE ROW LEVEL SECURITY")
        if not (force or covered):
            errors.append(f"SEC-21: {display} is missing FORCE ROW LEVEL SECURITY")
        if not (policy_ok or covered):
            errors.append(
                f"SEC-21: {display} is missing a tenant_isolation policy on current_setting('app.tenant_id')"
            )
    return errors


def check_migrations(directory: Path | None = None) -> list[str]:
    sql = migration_sql(directory)
    if not sql.strip():
        return ["SEC-21: no Flyway migrations found"]
    return check_sql(sql)
