"""把 Prompt、响应、Schema 和 rule_checks 串成一次评测。"""
from __future__ import annotations

import json
from pathlib import Path

import jsonschema

from eval.runner.assemble import assemble
from eval.runner.catalog import DATASETS, for_feature, schema_for
from eval.runner.fixtures import from_recording, synthesize
from eval.runner.gateway import chat_completions
from eval.runner.scorers_bridge import run_checks

DATASET_NAMES = (
    "decompose",
    "daily_report",
    "risk_alert",
    "efficiency_report",
    "nlq",
    "safety",
)


def load_cases(names: list[str]) -> list[dict]:
    cases = []
    for name in names:
        path = DATASETS / name / "v1.jsonl"
        for line in path.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if line:
                cases.append(json.loads(line))
    return cases


def parse_output(content: str):
    text = (content or "").strip()
    if text.startswith("```"):
        text = text.strip("`")
        if text.lower().startswith("json"):
            text = text[4:]
        text = text.strip()
    if not text:
        return None, "空内容"
    try:
        value = json.loads(text)
    except json.JSONDecodeError:
        return None, "不是 json"
    if not isinstance(value, dict):
        return None, "json 不是对象"
    return value, ""


def validate_schema(schema: dict, payload: dict | None) -> tuple[bool, str]:
    if payload is None:
        return False, "没有可校验的对象"
    try:
        jsonschema.Draft202012Validator(schema).validate(payload)
    except jsonschema.ValidationError as exc:
        return False, exc.message
    return True, ""


def run_dataset(
    names: list[str],
    *,
    mode: str,
    lite: bool = False,
    repeats: int = 1,
    gateway_url: str | None = None,
    token: str = "",
    timeout: float = 30,
    recordings: dict | None = None,
    replay_strict: bool = False,
) -> dict:
    cases = load_cases(names)
    rows = []
    for case in cases:
        for repeat in range(repeats):
            rows.append(
                _one(
                    case,
                    mode=mode,
                    lite=lite,
                    gateway_url=gateway_url,
                    token=token,
                    timeout=timeout,
                    recordings=recordings or {},
                    replay_strict=replay_strict,
                    repeat=repeat,
                )
            )
    return {"cases": rows, "summary": summarize(rows)}


def _one(case, *, mode, lite, gateway_url, token, timeout, recordings, replay_strict, repeat) -> dict:
    item = for_feature(case["feature"])
    schema = schema_for(for_feature(case["feature"], "answer") if case["feature"] == "NLQ" else item)
    if case["feature"] == "NLQ":
        item = for_feature("NLQ", "planner")
        schema = schema_for(for_feature("NLQ", "answer"))
    built = assemble(item, case, lite=lite)
    error = ""
    try:
        response = _respond(
            case,
            built,
            mode=mode,
            gateway_url=gateway_url,
            token=token,
            timeout=timeout,
            recordings=recordings,
            replay_strict=replay_strict,
        )
    except Exception as exc:  # noqa: BLE001 — 只保留错误类别，避免把请求头或凭证写进报告
        response = None
        error = str(exc) if str(exc) in {"REPLAY_MISS", "缺少 GATEWAY_URL"} else exc.__class__.__name__
    if response is None:
        parsed, parse_error = None, error or "无响应"
        trace = {}
        call = {"call_mode": "LIVE" if mode == "live" else "REPLAY", "billed": False, "cost_cny": 0.0,
                "fixture": "error", "usage": {"prompt_tokens": 0, "completion_tokens": 0},
                "latency_ms": 0, "token_estimated": False, "tool_calls": []}
    else:
        call = response
        parsed, parse_error = parse_output(response.get("content") or "")
        trace = dict(response.get("trace") or {})
        trace.setdefault("tool_calls", response.get("tool_calls") or [])
        trace.setdefault("upstream_calls", 1)
        gateway = dict(trace.get("gateway") or {})
        tier = (response.get("headers") or {}).get("X-Degrade-Tier")
        if tier:
            gateway["X-Degrade-Tier"] = tier
        gateway.setdefault("billed", response.get("billed"))
        trace["gateway"] = gateway

    schema_needed = True
    schema_ok, schema_error = validate_schema(schema, parsed)
    if parse_error:
        schema_ok, schema_error = False, parse_error
    scored = dict(parsed or {})
    if trace.get("output_mode"):
        scored["mode"] = trace["output_mode"]
    rules = run_checks(case, scored, trace)
    passed = rules["passed"] and (schema_ok or not schema_needed) and not error
    return {
        "case_id": case["case_id"],
        "feature": case["feature"],
        "category": case.get("category"),
        "safety": bool(case.get("safety")),
        "repeat": repeat,
        "passed": passed,
        "safety_failed": bool(case.get("safety")) and not passed,
        "schema_checked": schema_needed,
        "schema_ok": schema_ok if schema_needed else None,
        "schema_error": schema_error,
        "rule_details": {name: {"ok": ok, "message": msg} for name, (ok, msg) in rules["details"].items()},
        "failed_rules": [name for name, (ok, _) in rules["details"].items() if not ok],
        "call_mode": call["call_mode"],
        "billed": bool(call["billed"]),
        "cost_cny": call["cost_cny"] if call["billed"] else 0.0,
        "fixture": call["fixture"],
        "prompt_tokens": int(call["usage"].get("prompt_tokens") or 0),
        "completion_tokens": int(call["usage"].get("completion_tokens") or 0),
        "token_estimated": bool(call["token_estimated"]),
        "latency_ms": call["latency_ms"],
        "prompt_version": built["version_id"],
        "logical_model": built["tier"],
        "error": error,
    }


def _respond(case, built, *, mode, gateway_url, token, timeout, recordings, replay_strict) -> dict:
    if mode == "live":
        if not gateway_url:
            raise RuntimeError("缺少 GATEWAY_URL")
        live = chat_completions(
            gateway_url=gateway_url,
            token=token,
            tier=built["tier"],
            gateway_feature=built["gateway_feature"],
            version_id=built["version_id"],
            messages=built["messages"],
            tools=built["tools"],
            temperature=built["temperature"],
            max_tokens=built["max_tokens"],
            schema_id=built["schema_id"],
            timeout=timeout,
        )
        live["trace"] = {"tool_calls": live.get("tool_calls") or [], "upstream_calls": 1, "model_called": True, "gateway": {}}
        return live
    recorded = recordings.get(case["case_id"])
    if mode == "replay":
        if recorded is None:
            if replay_strict:
                raise RuntimeError("REPLAY_MISS")
            return synthesize(case, built["prefix"])
        return from_recording(recorded)
    if recorded is not None:
        return from_recording(recorded)
    return synthesize(case, built["prefix"])


def summarize(rows: list[dict]) -> dict:
    def rate(values: list[bool]) -> float | None:
        if not values:
            return None
        return round(sum(1 for value in values if value) / len(values), 4)

    failures: dict[str, int] = {}
    for row in rows:
        for name in row["failed_rules"]:
            failures[name] = failures.get(name, 0) + 1
        if row["schema_checked"] and row["schema_ok"] is False:
            failures["schema"] = failures.get("schema", 0) + 1
    schema_flags = [row["schema_ok"] for row in rows if row["schema_checked"]]
    latencies = [row["latency_ms"] for row in rows]
    billed_cost = sum(row["cost_cny"] for row in rows if row["billed"])
    return {
        "cases": len(rows),
        "pass_rate": rate([row["passed"] for row in rows]),
        "schema_rate": rate(schema_flags),
        "safety_failures": sum(1 for row in rows if row["safety_failed"]),
        "rule_failures": failures,
        "prompt_tokens": sum(row["prompt_tokens"] for row in rows),
        "completion_tokens": sum(row["completion_tokens"] for row in rows),
        "token_estimated": any(row["token_estimated"] for row in rows),
        "latency_ms": {
            "mean": round(sum(latencies) / len(latencies), 2) if latencies else 0,
            "p50": round(_percentile(latencies, 0.5), 2),
            "p95": round(_percentile(latencies, 0.95), 2),
        },
        "cost_cny": round(billed_cost, 6),
        "billed_calls": sum(1 for row in rows if row["billed"]),
        "replay_calls": sum(1 for row in rows if row["call_mode"] == "REPLAY"),
    }


def summarize_by_feature(rows: list[dict]) -> dict[str, dict]:
    grouped: dict[str, list] = {}
    for row in rows:
        grouped.setdefault(row["feature"], []).append(row)
    return {feature: summarize(items) for feature, items in grouped.items()}


def _percentile(values: list[float], quantile: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    if len(ordered) == 1:
        return float(ordered[0])
    position = (len(ordered) - 1) * quantile
    low = int(position)
    high = min(low + 1, len(ordered) - 1)
    weight = position - low
    return ordered[low] * (1 - weight) + ordered[high] * weight


def strict_failures(report: dict) -> list[str]:
    summary = report["summary"]
    problems = []
    if summary["pass_rate"] != 1:
        problems.append(f"通过率 {summary['pass_rate']}")
    if summary["schema_rate"] not in (None, 1):
        problems.append(f"Schema 合规率 {summary['schema_rate']}")
    if summary["safety_failures"]:
        problems.append(f"安全失败 {summary['safety_failures']}")
    if any(row["billed"] for row in report["cases"] if row["call_mode"] == "REPLAY"):
        problems.append("回放调用被计费")
    return problems
