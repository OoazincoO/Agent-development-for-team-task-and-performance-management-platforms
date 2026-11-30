"""SEC-21：迁移目录里带 tenant_id 的表必须启用并强制 RLS，且策略不带 missing_ok。"""

from __future__ import annotations

import re
from pathlib import Path

MIGRATION_DIR = (
    Path(__file__).resolve().parents[2] / "main" / "resources" / "db" / "migration"
)

_ONE_ARG_SETTING = re.compile(
    r"current_setting\(\s*'app\.tenant_id'\s*\)",
    re.IGNORECASE,
)
_TWO_ARG_SETTING = re.compile(
    r"current_setting\(\s*'app\.tenant_id'\s*,",
    re.IGNORECASE,
)
_APPLY_CALL = re.compile(
    r"\bbiz\.apply_tenant_rls\(\s*'([A-Za-z_][A-Za-z0-9_]*)'\s*,\s*'([A-Za-z_][A-Za-z0-9_]*)'\s*\)",
    re.IGNORECASE,
)
_PASSWORD = re.compile(r"\bPASSWORD\b", re.IGNORECASE)
_DOLLAR = re.compile(r"\$[A-Za-z0-9_]*\$")


def migration_sql(directory: Path | None = None) -> str:
    root = directory or MIGRATION_DIR
    files = sorted(root.glob("V*.sql"))
    if not files:
        return ""
    parts = []
    for path in files:
        parts.append(f"-- {path.name}\n")
        parts.append(path.read_text(encoding="utf-8"))
        parts.append("\n")
    return "".join(parts)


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

    applied = {(schema, table) for schema, table in _APPLY_CALL.findall(stripped)}
    visible_sql = _mask_dollar_bodies(stripped)
    for schema, table, body, qualified in _create_tables(visible_sql):
        if not _has_column(body, "tenant_id"):
            continue
        display = f"{schema}.{table}" if qualified else table
        if not qualified:
            errors.append(f"SEC-21: {display} has tenant_id but is not schema-qualified")
            continue
        enable, force, policy_ok = _explicit_rls(stripped, schema, table)
        covered_by_template = template_ok and (schema, table) in applied
        if not (enable or covered_by_template):
            errors.append(f"SEC-21: {display} is missing ENABLE ROW LEVEL SECURITY")
        if not (force or covered_by_template):
            errors.append(f"SEC-21: {display} is missing FORCE ROW LEVEL SECURITY")
        if not (policy_ok or covered_by_template):
            errors.append(
                f"SEC-21: {display} is missing a tenant_isolation policy on current_setting('app.tenant_id')"
            )
    return errors


def check_migrations(directory: Path | None = None) -> list[str]:
    sql = migration_sql(directory)
    if not sql.strip():
        return ["SEC-21: no Flyway migrations found"]
    return check_sql(sql)
