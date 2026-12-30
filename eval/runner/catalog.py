"""读取 prompts/manifest.yaml 与各版本文件。"""
from __future__ import annotations

import json
from functools import lru_cache
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
PROMPTS = ROOT / "ai-assistant" / "src" / "main" / "resources" / "prompts"
DATASETS = ROOT / "eval" / "datasets"
RUBRICS = ROOT / "eval" / "rubrics"
SCORERS = ROOT / "eval" / "scorers"

FEATURE_DIRS = {
    "DECOMPOSE": "decompose",
    "DAILY_REPORT": "daily_report",
    "RISK_ALERT": "risk_alert",
    "EFFICIENCY_REPORT": "efficiency_report",
    "NLQ": "nlq",
    "JUDGE": "judge",
}


def read_text(rel: str) -> str:
    return (PROMPTS / rel).read_text(encoding="utf-8")


def read_jsonl(rel: str) -> list[dict]:
    rows = []
    for line in read_text(rel).splitlines():
        line = line.strip()
        if line:
            rows.append(json.loads(line))
    return rows


@lru_cache(maxsize=1)
def manifest() -> dict:
    return yaml.safe_load((PROMPTS / "manifest.yaml").read_text(encoding="utf-8"))


def prompts() -> list[dict]:
    return list(manifest()["prompts"])


def common_rules() -> str:
    return read_text("_common/rules@v1.md").strip()


def by_version(version_id: str) -> dict:
    for item in prompts():
        if item["version_id"] == version_id:
            return item
    raise KeyError(version_id)


def for_feature(feature: str, stage: str | None = None) -> dict:
    rows = [item for item in prompts() if item["feature"] == feature]
    if stage:
        rows = [item for item in rows if item.get("stage") == stage]
    if not rows:
        raise KeyError(feature if not stage else f"{feature}:{stage}")
    if feature == "NLQ" and stage is None:
        return next(item for item in rows if item.get("stage") == "planner")
    return rows[0]


def schema_for(item: dict) -> dict:
    return json.loads(read_text(item["schema"]))


def tools_for(item: dict) -> list | None:
    rel = item.get("tools")
    if not rel:
        return None
    tools = json.loads(read_text(rel))
    return sorted(tools, key=lambda tool: tool["function"]["name"])


def fewshot_for(item: dict, lite: bool) -> list[dict]:
    use_lite = bool(lite and item.get("lite_applies"))
    rel = item["fewshot_lite"] if use_lite else item["fewshot"]
    rows = read_jsonl(rel)
    if item["feature"] == "JUDGE":
        return rows
    return rows


def rubric_text(feature: str) -> str:
    name = {
        "DECOMPOSE": "decompose_v1.md",
        "DAILY_REPORT": "daily_report_v1.md",
        "RISK_ALERT": "risk_alert_v1.md",
        "EFFICIENCY_REPORT": "efficiency_report_v1.md",
        "NLQ": "nlq_v1.md",
    }[feature]
    return (RUBRICS / name).read_text(encoding="utf-8").strip()
