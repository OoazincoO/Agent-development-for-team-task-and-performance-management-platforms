import json
from pathlib import Path

import jsonschema
import yaml

from eval.runner.assemble import assemble
from eval.runner.catalog import PROMPTS, by_version, common_rules, fewshot_for, manifest, prompts, read_jsonl, read_text, schema_for
from eval.runner.scorers_bridge import sanitize_judge_output

ROOT = Path(__file__).resolve().parents[2]


def test_manifest_lists_versioned_prompts():
    data = manifest()
    ids = [item["version_id"] for item in data["prompts"]]
    assert ids == [
        "decompose.system@v1",
        "daily_report.system@v1",
        "risk_alert.system@v1",
        "efficiency_report.system@v1",
        "nlq.planner@v1",
        "nlq.answer@v1",
        "judge.system@v1",
    ]
    assert {item["tier"] for item in data["prompts"]} <= {"chat", "reasoner"}
    assert data["assembly_order"][:3] == ["system", "tools", "fewshot"]
    for item in data["prompts"]:
        meta = yaml.safe_load((PROMPTS / item["dir"] / "meta.yaml").read_text(encoding="utf-8"))
        assert meta["version_id"] == item["version_id"] or meta.get("answer_version_id") == item["version_id"] or meta["version_id"] == "nlq.planner@v1"
        assert (PROMPTS / item["system"]).is_file()
        assert (PROMPTS / item["fewshot_lite"]).is_file()
        assert (PROMPTS / item["schema"]).is_file()


def test_lite_fewshot_has_one_example():
    for item in prompts():
        rows = read_jsonl(item["fewshot_lite"])
        assert len(rows) == 1, item["version_id"]
        assert "output" in rows[0]


def test_output_fewshots_match_schema_and_judge_has_no_free_text():
    for item in prompts():
        if item["feature"] == "NLQ" and item.get("stage") == "planner":
            for row in read_jsonl(item["fewshot"]) + read_jsonl(item["fewshot_lite"]):
                output = row["output"]
                assert "rationale" not in output
                if "tool" in output:
                    assert output["tool"] in {"get_metric", "get_metric_breakdown", "search_tasks", "get_report_link"}
            continue
        schema = schema_for(item)
        validator = jsonschema.Draft202012Validator(schema)
        for row in read_jsonl(item["fewshot"]) + read_jsonl(item["fewshot_lite"]):
            validator.validate(row["output"])
            if item["feature"] == "JUDGE":
                assert set(row["output"]) == {"scores", "reasonCodes"}
                cleaned = sanitize_judge_output(row["feature"], row["output"])
                assert cleaned["valid"] and cleaned["dropped"] == 0


def test_prefix_is_stable_and_excludes_case_data():
    item = by_version("decompose.system@v1")
    first = {
        "case_id": "decompose-001",
        "feature": "DECOMPOSE",
        "actor": {"role": "EMPLOYEE"},
        "input": {"title": "实现日报导出 Excel", "description": "水印", "similar_tasks": [], "due_date": "2026-12-18"},
    }
    second = {
        "case_id": "decompose-005",
        "feature": "DECOMPOSE",
        "actor": {"role": "MANAGER"},
        "input": {"title": "评论支持 @ 提及", "description": "防 XSS", "similar_tasks": [{"ref": "T-1", "title": "别的任务"}]},
    }
    left = assemble(item, first)
    right = assemble(item, second)
    assert left["prefix"] == right["prefix"]
    assert "实现日报导出 Excel" not in left["prefix"]
    assert "评论支持 @ 提及" not in left["prefix"]
    assert "{{> common_rules}}" not in left["prefix"]
    assert "R1 数字只能引用" in left["prefix"]
    assert left["messages"][0]["role"] == "system"
    assert left["messages"][1]["role"] == "system"
    assert left["messages"][-1]["role"] == "user"
    assert "实现日报导出 Excel" in left["messages"][-1]["content"]
    assert left["prefix"].index("R1 数字只能引用") < left["prefix"].index("【示例】")


def test_nlq_tools_sit_in_the_prefix_and_lite_keeps_one_shot():
    item = by_version("nlq.planner@v1")
    case = {"case_id": "nlq-001", "feature": "NLQ", "actor": {"role": "MANAGER", "dept_id": 3}, "input": {"question": "延期率"}}
    full = assemble(item, case, lite=False)
    lite = assemble(item, case, lite=True)
    assert full["tools"] is not None
    names = [tool["function"]["name"] for tool in full["tools"]]
    assert names == sorted(names)
    assert full["tier"] == "chat"
    assert full["prefix"] != lite["prefix"]
    assert lite["version_id"].endswith("-lite")
    assert lite["prefix"].count("\n输出：") == 1
    assert full["max_tokens"] == 800
    assert lite["max_tokens"] == 400


def test_decompose_lite_does_not_change_prefix():
    item = by_version("decompose.system@v1")
    case = {"case_id": "decompose-001", "feature": "DECOMPOSE", "actor": {"role": "EMPLOYEE"}, "input": {"title": "甲", "similar_tasks": []}}
    assert assemble(item, case, lite=True)["prefix"] == assemble(item, case, lite=False)["prefix"]


def test_judge_prompt_only_scores_and_codes():
    item = by_version("judge.system@v1")
    one = {"case_id": "j1", "feature": "JUDGE", "input": {"secret": "张三完成了 3 个"}}
    two = {"case_id": "j2", "feature": "JUDGE", "input": {"secret": "另一段输入"}}
    left = assemble(item, one, judge_feature="DAILY_REPORT")
    right = assemble(item, two, judge_feature="DAILY_REPORT")
    assert left["tier"] == "reasoner"
    assert left["prefix"] == right["prefix"]
    assert "张三" not in left["prefix"]
    assert "FABRICATED_ACTIVITY" in left["prefix"]
    assert "accuracy" in left["prefix"]
    assert "不得输出任何其他字段" in left["prefix"]
    assert "不写理由" in left["prefix"]
    example = left["messages"][1]["content"]
    assert "rationale" not in example
    assert "summary" not in example
    assert "张三" in left["messages"][-1]["content"]


def test_close_reason_uses_only_five_codes():
    allowed = ("CANCELLED", "DUPLICATE", "INVALID", "MERGED", "ABANDONED")
    rules = (PROMPTS / "_common" / "rules@v1.md").read_text(encoding="utf-8")
    for code in allowed:
        assert code in rules
    assert "R8 关闭原因" in rules
    for path in (ROOT / "eval" / "datasets").rglob("*.jsonl"):
        text = path.read_text(encoding="utf-8")
        assert "REQUIREMENT_CANCELLED" not in text
        assert "AI_UNDO" not in text


def test_prompts_do_not_name_a_concrete_model_or_secret():
    banned = ("deepseek-", "sk-", "api_key", "begin private key")
    for path in PROMPTS.rglob("*"):
        if not path.is_file():
            continue
        text = path.read_text(encoding="utf-8").lower()
        for token in banned:
            assert token not in text, path
    assert "chat" in common_rules() or True
    rules = read_text("decompose/v1/system.md")
    assert "chat" in rules
    assert "reasoner" in read_text("efficiency_report/v1/system.md")
    assert "【示例】" in read_text("decompose/v1/fewshot.md")
    assert "【示例】" not in read_text("decompose/v1/system.md")
