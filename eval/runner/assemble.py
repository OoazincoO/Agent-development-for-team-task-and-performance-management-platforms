"""按前缀缓存顺序组装消息：system → tools → few-shot → 本次数据。"""
from __future__ import annotations

import hashlib
import json
from datetime import date

from eval.runner.catalog import common_rules, fewshot_for, read_text, rubric_text, tools_for

RULES_MARK = "{{> common_rules}}"
CLOSING = "请按输出格式输出 json。"


def boundary_for(case_id: str) -> str:
    """评测用确定性边界（6 字节十六进制）。线上由 AI 服务每次随机生成。"""
    return hashlib.sha256(case_id.encode("utf-8")).hexdigest()[:12]


def escape_untrusted(text: str) -> str:
    return text.replace("</data>", "＜/data＞").replace("<data", "＜data")


def _dump(value) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def expand_system(template: str, *, feature: str | None = None) -> str:
    system = template
    if RULES_MARK in system:
        system = system.replace(RULES_MARK, common_rules())
    if feature and "{{feature}}" in system:
        from eval.runner.scorers_bridge import reason_codes

        system = (
            system.replace("{{feature}}", feature)
            .replace("{{rubric}}", rubric_text(feature))
            .replace("{{reason_codes}}", ", ".join(reason_codes(feature)))
        )
    return system.strip()


def fewshot_block(rows: list[dict], feature: str | None = None) -> str:
    picked = rows
    if feature and any(row.get("feature") for row in rows):
        picked = [row for row in rows if row.get("feature") == feature]
    lines = ["【示例】"]
    for row in picked:
        payload = row.get("input", row.get("user"))
        lines.append("输入：" + _dump(payload))
        lines.append("输出：" + _dump(row["output"]))
    return "\n".join(lines)


def _workdays(today: str, due: str | None) -> str:
    if not due:
        return "未知"
    try:
        start = date.fromisoformat(today)
        end = date.fromisoformat(due)
    except ValueError:
        return "未知"
    if end <= start:
        return "0"
    return str((end - start).days * 5 // 7)


def _similar_blocks(items: list, boundary: str) -> str:
    if not items:
        return "（没有检索到相似的历史任务，请按通用工作流程拆解。）"
    chunks = []
    for item in items[:5]:
        body = escape_untrusted(_dump(item))
        ref = item.get("ref", "")
        chunks.append(
            f'<data id="{boundary}" kind="similar_task" ref="{ref}">\n{body}\n</data>'
        )
    return "\n".join(chunks)


def render_user(item: dict, case: dict) -> str:
    """填充 user.tmpl。变量只出现在这条用户消息里。"""
    inp = case.get("input") or {}
    actor = case.get("actor") or {}
    boundary = boundary_for(case["case_id"])
    today = str(inp.get("date") or "2026-12-04")
    template = read_text(item["user"])
    data = escape_untrusted(_dump(inp))
    role = str(actor.get("role") or "EMPLOYEE")
    filled = (
        template.replace("{{today}}", today)
        .replace("{{role}}", role)
        .replace("{{boundary}}", boundary)
        .replace("{{data_json}}", data)
        .replace("{{dept_scope_label}}", "dept:" + str(actor.get("dept_id", "")))
        .replace("{{time_range}}", str(inp.get("time_range") or "未提供"))
        .replace("{{input_desensitized}}", data)
        .replace("{{output_desensitized}}", "")
    )
    if item["feature"] == "DECOMPOSE":
        task = {
            "title": inp.get("title"),
            "description": inp.get("description"),
            "priority": inp.get("priority"),
            "due_date": inp.get("due_date"),
            "estimate_hours": inp.get("estimate_hours"),
        }
        filled = (
            filled.replace("{{workdays_to_due}}", _workdays(today, inp.get("due_date")))
            .replace("{{task_json}}", escape_untrusted(_dump(task)))
            .replace("{{similar_blocks}}", _similar_blocks(inp.get("similar_tasks") or [], boundary))
        )
    if item["feature"] == "DAILY_REPORT":
        filled = filled.replace("{{activity_json}}", data)
    if CLOSING not in filled:
        filled = filled.rstrip() + "\n" + CLOSING
    return filled


def assemble(item: dict, case: dict, *, lite: bool = False, judge_feature: str | None = None) -> dict:
    """返回 messages、tools、prefix（①–③ 的字节）和版本 ID。"""
    use_lite = bool(lite and item.get("lite_applies"))
    feature_for_slots = judge_feature if item["feature"] == "JUDGE" else None
    system = expand_system(read_text(item["system"]), feature=feature_for_slots)
    shots = fewshot_for(item, use_lite)
    few = fewshot_block(shots, feature_for_slots)
    tools = tools_for(item)
    messages = [
        {"role": "system", "content": system},
        {"role": "system", "content": few},
        {"role": "user", "content": render_user(item, case)},
    ]
    prefix_parts = [system, few]
    if tools:
        prefix_parts.append(_dump(tools))
    version_id = item["version_id"] + ("-lite" if use_lite else "")
    max_tokens = item["max_tokens"]
    if use_lite and item.get("lite_max_tokens"):
        max_tokens = item["lite_max_tokens"]
    tier = item["tier"]
    if use_lite and item.get("lite_tier"):
        tier = item["lite_tier"]
    return {
        "messages": messages,
        "tools": tools,
        "prefix": "\n".join(prefix_parts),
        "version_id": version_id,
        "tier": tier,
        "temperature": item.get("temperature", 0),
        "max_tokens": max_tokens,
        "schema_id": item.get("schema_id"),
        "gateway_feature": item.get("gateway_feature") or item["feature"],
    }
