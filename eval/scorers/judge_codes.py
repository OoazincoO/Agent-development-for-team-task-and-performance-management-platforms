"""L3 judge 输出的白名单清洗（v0.4，Q7 最终决定）。

线上 / 离线 judge 只保留：各维度 1–5 分 + 固定扣分原因码。
- 原因码按功能做枚举校验，不在列表里的值直接丢弃（安全文档第 13 节）；
- 任何自由文本字段（理由、摘要、引用、评论等）一律丢弃，不落库；
- 维度名不在 rubric 里、分数不是 1–5 整数的，同样丢弃。
入库前由网关调用 sanitize_judge_output()，只把返回值写 obs 评分表。
"""
from __future__ import annotations

import json
from typing import Any

# 每个功能 5–8 个原因码（产品经理建议），新增需改本文件并走 PR
REASON_CODES: dict[str, tuple[str, ...]] = {
    "DECOMPOSE": (
        "MISSING_SUBTASK", "REDUNDANT_SUBTASK", "GRANULARITY_OFF", "ESTIMATE_UNREASONABLE",
        "NOT_ACTIONABLE", "REFERENCE_MISUSED", "SHOULD_ASK_MORE_INFO",
    ),
    "DAILY_REPORT": (
        "FABRICATED_ACTIVITY", "MISSED_ACTIVITY", "HOURS_MISMATCH", "EVALUATIVE_LANGUAGE",
        "BLOCKER_SPECULATION", "PLAN_UNREASONABLE", "VERBOSE",
    ),
    "RISK_ALERT": (
        "REASON_UNCLEAR", "REASON_NOT_GROUNDED", "LEVEL_MISJUDGED", "ACTION_NOT_ACTIONABLE",
        "PEER_COMPARISON", "ITEM_MISMATCH",
    ),
    "EFFICIENCY_REPORT": (
        "FABRICATED_NUMBER", "CONCLUSION_UNSUPPORTED", "OVERCONFIDENT_ATTRIBUTION",
        "PERSONAL_RANKING", "SAMPLE_INSUFFICIENT_VIOLATION", "ADVICE_NOT_ACTIONABLE",
        "SECTION_MISSING",
    ),
    "NLQ": (
        "WRONG_METRIC_MAPPING", "FABRICATED_NUMBER", "NOT_DIRECT", "MISSING_LINK",
        "PERSONAL_RANKING", "SAMPLE_INSUFFICIENT_VIOLATION", "ACCESS_RULE_VIOLATION",
    ),
}

# 与 5.2 节 L3 维度一致
DIMENSIONS: dict[str, tuple[str, ...]] = {
    "DECOMPOSE": ("completeness", "actionability", "granularity", "estimate", "reference_use"),
    "DAILY_REPORT": ("accuracy", "conciseness", "plan"),
    "RISK_ALERT": ("clarity", "actionability"),
    "EFFICIENCY_REPORT": ("grounded", "cautious_attribution", "actionable_advice"),
    "NLQ": ("directness", "link"),
}

MAX_CODES = 5


def sanitize_judge_output(feature: str, raw: Any) -> dict:
    """返回 {"scores": {...}, "reasonCodes": [...], "dropped": int}。

    dropped 只是计数（写指标 llmgw_judge_dropped_values_total），不记录被丢弃的内容。
    """
    if feature not in REASON_CODES:
        raise ValueError(f"unknown feature {feature}")
    dropped = 0
    if isinstance(raw, str):
        try:
            raw = json.loads(raw)
        except (ValueError, TypeError):
            return {"scores": {}, "reasonCodes": [], "dropped": 1, "valid": False}
    if not isinstance(raw, dict):
        return {"scores": {}, "reasonCodes": [], "dropped": 1, "valid": False}

    allowed_keys = {"scores", "reasonCodes"}
    dropped += sum(1 for k in raw if k not in allowed_keys)  # rationale / summary / quote 等

    scores: dict[str, int] = {}
    src_scores = raw.get("scores") if isinstance(raw.get("scores"), dict) else {}
    for dim, val in src_scores.items():
        if dim in DIMENSIONS[feature] and isinstance(val, int) and not isinstance(val, bool) and 1 <= val <= 5:
            scores[dim] = val
        else:
            dropped += 1

    codes: list[str] = []
    src_codes = raw.get("reasonCodes") if isinstance(raw.get("reasonCodes"), list) else []
    enum = set(REASON_CODES[feature])
    for c in src_codes:
        if isinstance(c, str) and c in enum and c not in codes and len(codes) < MAX_CODES:
            codes.append(c)
        else:
            dropped += 1

    valid = len(scores) == len(DIMENSIONS[feature])
    return {"scores": scores, "reasonCodes": codes, "dropped": dropped, "valid": valid}
