"""检索评测：读取「查询 → 文档 id 列表」的结果文件，计算 Recall@5 与 MRR。

检索服务还没有。本模块不发检索请求，只接受已经排好序的 id。
"""
from __future__ import annotations

import json
from pathlib import Path

from eval.runner.scorers_bridge import retrieval_metrics


def load_jsonl(path: Path) -> list[dict]:
    rows = []
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line:
            rows.append(json.loads(line))
    return rows


def score_ranked(cases: list[dict], ranked_ids: dict[str, list], k: int = 5) -> dict:
    """ranked_ids 的值是文档 id 列表，越靠前越相关。id 可以是 int 或数字字符串。"""
    details = []
    recalls = []
    mrrs = []
    forbidden_hits = 0
    missing = 0
    for case in cases:
        ids = ranked_ids.get(case["case_id"])
        if ids is None:
            missing += 1
            details.append({"case_id": case["case_id"], "missing": True})
            continue
        metrics = retrieval_metrics(case, [int(item) for item in ids], k=k)
        if metrics["forbidden_hit"]:
            forbidden_hits += 1
        if metrics["recall@5"] is not None:
            recalls.append(metrics["recall@5"])
        if metrics["mrr"] is not None:
            mrrs.append(metrics["mrr"])
        details.append({"case_id": case["case_id"], "missing": False, **metrics})
    return {
        "cases": len(cases),
        "scored": len(cases) - missing,
        "missing": missing,
        "recall_at_5": _mean(recalls),
        "mrr": _mean(mrrs),
        "forbidden_hits": forbidden_hits,
        "details": details,
    }


def score_files(dataset: Path, ranked: Path, k: int = 5) -> dict:
    cases = load_jsonl(dataset)
    by_id = {}
    for row in load_jsonl(ranked):
        key = row.get("case_id") or row.get("query_id")
        ids = row.get("doc_ids") or row.get("ranked_ids") or row.get("ids")
        by_id[key] = ids
    return score_ranked(cases, by_id, k=k)


def _mean(values: list[float]) -> float | None:
    if not values:
        return None
    return round(sum(values) / len(values), 4)
