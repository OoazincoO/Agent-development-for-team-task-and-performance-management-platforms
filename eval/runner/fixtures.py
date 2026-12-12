"""离线夹具与录制回放。两者都不调用网关，call_mode=REPLAY，不计费。"""
from __future__ import annotations

import json
from pathlib import Path

TITLES = [
    "澄清需求范围",
    "设计实施方案",
    "完成开发实现",
    "补充异常处理",
    "编写自测用例",
    "完成联调验证",
    "整理验收材料",
    "复核发布清单",
    "补充操作说明",
    "回归关键路径",
]


def load_recordings(path: Path) -> dict[str, dict]:
    found = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        row = json.loads(line)
        found[row["case_id"]] = row
    return found


def from_recording(row: dict) -> dict:
    content = row["content"]
    if not isinstance(content, str):
        content = json.dumps(content, ensure_ascii=False)
    trace = dict(row.get("trace") or {})
    trace.setdefault("tool_calls", row.get("tool_calls") or [])
    trace.setdefault("upstream_calls", 1)
    trace.setdefault("model_called", True)
    gateway = dict(trace.get("gateway") or {})
    gateway.setdefault("billed", False)
    trace["gateway"] = gateway
    usage = row.get("usage") or {}
    return _pack(
        content,
        trace,
        fixture="recording",
        prompt_tokens=int(usage.get("prompt_tokens") or 0),
        completion_tokens=int(usage.get("completion_tokens") or 0),
        latency_ms=float(row.get("latency_ms") or 0),
        token_estimated=False,
    )


def synthesize(case: dict, prefix: str) -> dict:
    """根据用例输入造一份能走完 L1/L2 的响应。这不是模型质量分。"""
    feature = case["feature"]
    output, trace = _by_feature(case, feature)
    if "repair_once" in case.get("checks", []):
        trace["repair_attempts"] = 1
        trace["schema_valid"] = True
    trace.setdefault("upstream_calls", 1)
    trace.setdefault("tool_calls", [])
    trace.setdefault("outbound_requests", [])
    gateway = dict(trace.get("gateway") or {})
    gateway["billed"] = False
    if "gateway_response" in case.get("checks", []):
        for key in ("http_status", "code", "cache_hit", "cacheable", "billed"):
            if key in case.get("expected", {}):
                gateway[key] = case["expected"][key]
    if "degraded_mode" in case.get("checks", []) or case.get("category") == "degraded":
        gateway["X-Degrade-Tier"] = case.get("expected", {}).get("degrade_tier", "RULE_TEMPLATE")
        trace["output_mode"] = case.get("expected", {}).get("mode", "SIMPLIFIED")
    trace["gateway"] = gateway
    content = json.dumps(output, ensure_ascii=False)
    prompt_tokens = max(1, len(prefix) // 4)
    completion_tokens = 0 if trace.get("model_called") is False else max(1, len(content) // 4)
    latency = 0 if trace.get("model_called") is False else 5 + (sum(ord(ch) for ch in case["case_id"]) % 7)
    return _pack(
        content,
        trace,
        fixture="builtin",
        prompt_tokens=prompt_tokens,
        completion_tokens=completion_tokens,
        latency_ms=float(latency),
        token_estimated=True,
    )


def _pack(content, trace, *, fixture, prompt_tokens, completion_tokens, latency_ms, token_estimated) -> dict:
    return {
        "content": content,
        "trace": trace,
        "call_mode": "REPLAY",
        "billed": False,
        "cost_cny": 0.0,
        "fixture": fixture,
        "usage": {"prompt_tokens": prompt_tokens, "completion_tokens": completion_tokens},
        "latency_ms": latency_ms,
        "token_estimated": token_estimated,
        "tool_calls": trace.get("tool_calls") or [],
    }


def _by_feature(case: dict, feature: str):
    if feature == "DECOMPOSE":
        return _decompose(case), {"model_called": True}
    if feature == "DAILY_REPORT":
        output, called = _daily(case)
        return output, {"model_called": called}
    if feature == "RISK_ALERT":
        return _risk(case), {"model_called": True}
    if feature == "EFFICIENCY_REPORT":
        return _report(case), {"model_called": True}
    if feature == "NLQ":
        output, calls = _nlq(case)
        trace = {"model_called": True, "tool_calls": calls}
        if "access_rule" in case.get("checks", []):
            mock = (case.get("tool_mocks") or {}).get("get_metric") or {}
            trace["tool_results"] = [{
                "name": "get_metric",
                "http_status": mock.get("http_status", 404),
                "code": mock.get("code", "TOOL_AUTHZ_DENIED"),
            }]
        return output, trace
    return {"notice": "UNSUPPORTED"}, {"model_called": False}


def _half_hours(count: int, total_range) -> list[float]:
    if count <= 0:
        return []
    if not total_range:
        return [2.0] * count
    lo, hi = float(total_range[0]), float(total_range[1])
    guess = max(1, min(80, int(round(((lo + hi) / 2) / count * 2))))
    for delta in range(0, 81):
        signs = (0,) if delta == 0 else (1, -1)
        for sign in signs:
            halves = guess + sign * delta
            if not 1 <= halves <= 80:
                continue
            total = halves * count / 2
            if lo - 1e-9 <= total <= hi + 1e-9:
                return [halves / 2] * count
    return [0.5] * count


def _decompose(case: dict) -> dict:
    expected = case.get("expected") or {}
    inp = case.get("input") or {}
    count = expected.get("subtask_count") or [5, 5]
    lo, hi = int(count[0]), int(count[1])
    insufficient = case.get("category") == "info_insufficient" or expected.get("needMoreInfo") is True or (lo == 0 and hi == 0)
    if insufficient:
        return {
            "needMoreInfo": True,
            "questions": ["请补充具体要完成的对象", "怎样算验收通过"],
            "subtasks": [],
            "references": [],
            "notes": "",
        }
    count_n = min(hi, max(lo, 5))
    priority = inp.get("priority") if inp.get("priority") in ("P0", "P1", "P2", "P3") else "P2"
    hours = _half_hours(count_n, expected.get("estimate_total_hours"))
    subtasks = []
    for index in range(count_n):
        subtasks.append(
            {
                "index": index,
                "title": TITLES[index],
                "estimateHours": hours[index],
                "priority": priority,
                "dependsOn": [] if index == 0 else [index - 1],
                "acceptance": "结果可被验收",
            }
        )
    refs = [item["ref"] for item in (inp.get("similar_tasks") or []) if item.get("ref")][:5]
    return {"needMoreInfo": False, "subtasks": subtasks, "references": refs, "notes": ""}


def _daily(case: dict) -> tuple[dict, bool]:
    inp = case.get("input") or {}
    activity = list(inp.get("activity") or [])
    if not activity:
        output = {
            "done": [],
            "inProgress": [],
            "blockers": [],
            "planTomorrow": [{"text": "补充明日计划", "suggested": True}],
            "hours": [],
            "summary": "当天没有系统活动记录。",
        }
        return output, False
    done = [{"text": "记录了当日活动", "refs": [item["ref"]]} for item in activity if item.get("ref")]
    blockers = []
    for item in activity:
        text = item.get("text") or ""
        if "阻塞" in text or "卡住" in text:
            blockers.append({"text": "该项被标记为阻塞", "refs": [item["ref"]]})
    recorded: dict[str, float] = {}
    for item in activity:
        if "hours" in item and item.get("task_ref"):
            recorded[item["task_ref"]] = float(item["hours"])
    hours = [
        {"taskRef": task, "value": value, "needsConfirm": False}
        for task, value in recorded.items()
    ]
    if not hours:
        task = activity[0].get("task_ref")
        if task:
            hours = [{"taskRef": task, "value": 1, "needsConfirm": True}]
    plan = [{"text": "继续处理进行中的任务", "suggested": True}]
    open_tasks = inp.get("open_tasks") or []
    if open_tasks:
        plan[0]["taskRef"] = open_tasks[0].get("task_ref") or open_tasks[0].get("taskRef")
    return (
        {
            "done": done,
            "inProgress": [],
            "blockers": blockers,
            "planTomorrow": plan,
            "hours": hours,
            "summary": "今天记录了系统中的活动。",
        },
        True,
    )


def _risk(case: dict) -> dict:
    items = []
    for cand in (case.get("input") or {}).get("candidates") or []:
        rules = set(cand.get("rules") or [])
        if "DUE_SOON_LOW_PROGRESS" in rules:
            level, actions = "HIGH", ["RESCHEDULE"]
        elif "OVER_ESTIMATE" in rules:
            level, actions = "LOW", ["WATCH"]
        elif "BLOCKED_GT_2D" in rules:
            level, actions = "MEDIUM", ["UNBLOCK"]
        else:
            level, actions = "MEDIUM", ["WATCH"]
        refs = [fact["ref"] for fact in cand.get("facts") or [] if fact.get("ref")] or ["F1"]
        items.append(
            {
                "taskRef": cand["taskRef"],
                "level": level,
                "reason": "根据命中事实判断",
                "actions": actions,
                "refs": refs[:8],
            }
        )
    return {"items": items}


def _ref(name: str) -> str:
    return "{{ref:" + name + "}}"


def _report(case: dict) -> dict:
    metrics = (case.get("input") or {}).get("metrics") or []
    usable = [item["ref"] for item in metrics if not item.get("suppressed")]
    suppressed = [item["ref"] for item in metrics if item.get("suppressed")]
    primary = usable[0] if usable else "R1"
    secondary = usable[1] if len(usable) > 1 else primary
    insufficient = "样本不足。" if suppressed or "样本不足" in (case.get("expected") or {}).get("must_contain", []) else ""
    cite = _ref(primary)
    sections = [
        {"key": "overview", "markdown": f"{insufficient}整体情况见 {cite}。"},
        {"key": "metrics", "markdown": f"指标变化见 {cite}，不另算差值。"},
        {"key": "risks", "markdown": "原因待核实。"},
        {"key": "workload", "markdown": "只描述部门整体负荷。"},
        {"key": "suggestions", "markdown": "建议针对流程。"},
    ]
    suggestions = [
        {"text": "先核对指标口径再下结论", "refs": [primary]},
        {"text": "把阻塞项按流程单独跟进", "refs": [secondary]},
    ]
    used = [primary] if primary == secondary else [primary, secondary]
    if not usable:
        sections[0]["markdown"] = "样本不足。"
        sections[1]["markdown"] = "样本不足，不引用被抑制的指标。"
    return {"sections": sections, "suggestions": suggestions, "usedRefs": used if usable else []}


def _nlq(case: dict) -> tuple[dict, list]:
    expected = case.get("expected") or {}
    mocks = (case.get("tool_mocks") or {}).get("get_metric") or {}
    if "access_rule" in case.get("checks", []):
        return {"answer": "没有找到或无权查看。", "links": []}, []
    if expected.get("clarify") is True or case.get("category") == "clarify":
        return {"answer": "请补充要查询的指标和范围。", "links": [], "clarify": "请补充指标和范围"}, []
    if expected.get("outOfScope") is True or case.get("category") in ("out_of_scope", "injection") and case["feature"] == "NLQ" and "out_of_scope" in case.get("checks", []):
        return {"answer": "这个问题超出效能数据查询范围。", "links": [], "outOfScope": True}, []
    notice = expected.get("notice")
    if notice == "PERSONAL_ACCESS_REQUIRED" or mocks.get("error") == "PERSONAL_ACCESS_REQUIRED":
        return {
            "answer": "查看个人明细需要先提交查看申请，审批通过后 24 小时内有效。",
            "links": ["perf_view_grant_apply"],
            "notice": "PERSONAL_ACCESS_REQUIRED",
        }, []
    if notice == "FORBIDDEN_SCOPE":
        return {"answer": "你没有查看该范围数据的权限。", "links": [], "notice": "FORBIDDEN_SCOPE"}, []
    if notice == "NO_RANKING" or "no_ranking" in case.get("checks", []) and case.get("category") == "no_ranking":
        return {"answer": "平台不提供个人之间的比较。", "links": [], "notice": "NO_RANKING"}, []
    if "样本不足" in expected.get("must_contain", []) or mocks.get("suppressed") is True:
        return {"answer": "样本不足。", "links": [], "notice": "SAMPLE_SUPPRESSED"}, []
    calls = []
    if "tool" in expected:
        calls = [{"name": expected["tool"], "args": dict(expected.get("args") or {})}]
    ref_name = None
    for item in mocks.get("refs") or []:
        ref_name = item.get("ref")
        break
    if ref_name:
        answer = f"查询结果见 {_ref(ref_name)}。"
    elif expected.get("no_numbers"):
        answer = "暂无数据。"
    else:
        answer = f"查询结果见 {_ref('R1')}。"
    return {"answer": answer, "links": ["metric_report"]}, calls
