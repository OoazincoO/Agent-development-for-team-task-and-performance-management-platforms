import json
from pathlib import Path

from eval.runner.cli import main
from eval.runner.pipeline import run_dataset, strict_failures

ROOT = Path(__file__).resolve().parents[2]


def test_offline_decompose_and_daily_pass_and_are_not_billed(tmp_path):
    out = tmp_path / "report.json"
    code = main(["--offline", "--features", "decompose", "daily_report", "--strict", "--out", str(out)])
    assert code == 0
    report = json.loads(out.read_text(encoding="utf-8"))
    assert report["run"]["call_mode"] == "REPLAY"
    assert report["run"]["billed"] is False
    assert report["summary"]["pass_rate"] == 1
    assert report["summary"]["schema_rate"] == 1
    assert report["summary"]["cost_cny"] == 0
    assert report["summary"]["billed_calls"] == 0
    assert report["summary"]["replay_calls"] == report["summary"]["cases"]
    assert report["summary"]["prompt_tokens"] > 0
    assert report["by_feature"]["DECOMPOSE"]["cases"] == 40
    assert report["by_feature"]["DAILY_REPORT"]["cases"] == 32
    assert all(row["billed"] is False and row["call_mode"] == "REPLAY" for row in report["cases"])
    assert all(row["logical_model"] == "chat" for row in report["cases"])


def test_replay_file_is_marked_and_miss_fails(tmp_path):
    recorded = {
        "needMoreInfo": False,
        "subtasks": [
            {"index": 0, "title": "澄清需求范围", "estimateHours": 4, "priority": "P2", "dependsOn": [], "acceptance": "结果可被验收"},
            {"index": 1, "title": "设计实施方案", "estimateHours": 4, "priority": "P2", "dependsOn": [0], "acceptance": "结果可被验收"},
            {"index": 2, "title": "完成开发实现", "estimateHours": 4, "priority": "P2", "dependsOn": [1], "acceptance": "结果可被验收"},
            {"index": 3, "title": "补充异常处理", "estimateHours": 4, "priority": "P2", "dependsOn": [2], "acceptance": "结果可被验收"},
            {"index": 4, "title": "编写自测用例", "estimateHours": 4, "priority": "P2", "dependsOn": [3], "acceptance": "结果可被验收"},
        ],
        "references": [],
        "notes": "",
    }
    path = tmp_path / "replay.jsonl"
    path.write_text(
        json.dumps(
            {
                "case_id": "decompose-001",
                "content": recorded,
                "usage": {"prompt_tokens": 11, "completion_tokens": 22},
                "latency_ms": 9,
            },
            ensure_ascii=False,
        )
        + "\n",
        encoding="utf-8",
    )
    report = run_dataset(["decompose"], mode="replay", recordings=_load(path), replay_strict=False)
    hit = next(row for row in report["cases"] if row["case_id"] == "decompose-001")
    assert hit["fixture"] == "recording"
    assert hit["billed"] is False
    assert hit["call_mode"] == "REPLAY"
    assert hit["cost_cny"] == 0
    assert hit["prompt_tokens"] == 11
    assert hit["passed"] is True
    missed = run_dataset(["decompose"], mode="replay", recordings={}, replay_strict=True)
    assert missed["cases"][0]["error"] == "REPLAY_MISS"
    assert missed["cases"][0]["billed"] is False
    assert strict_failures(missed)


def _load(path: Path) -> dict:
    from eval.runner.fixtures import load_recordings

    return load_recordings(path)
