"""命令行：离线夹具、录制回放，或调用网关。"""
from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

from eval.runner.fixtures import load_recordings
from eval.runner.pipeline import run_dataset, strict_failures, summarize_by_feature
from eval.runner.retrieval import score_files


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="跑版本化 Prompt 的离线或网关评测")
    parser.add_argument("--features", nargs="+", default=["decompose", "daily_report"])
    parser.add_argument("--offline", action="store_true", help="不连网关，用内置夹具或已有录制")
    parser.add_argument("--live", action="store_true", help="POST {GATEWAY_URL}/v1/chat/completions")
    parser.add_argument("--replay", type=Path, help="录制 jsonl。回放不计费，并标记 call_mode=REPLAY")
    parser.add_argument("--replay-strict", action="store_true", help="录制未命中记 REPLAY_MISS，不再用内置夹具")
    parser.add_argument("--lite", action="store_true", help="对允许精简的功能改用 1 条 few-shot")
    parser.add_argument("--repeats", type=int, default=1)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--strict", action="store_true", help="通过率或 Schema 合规率不是 1 时返回非 0")
    parser.add_argument("--retrieval-dataset", type=Path)
    parser.add_argument("--ranked", type=Path, help="检索结果 jsonl：case_id + doc_ids")
    parser.add_argument("--gateway-url", default=os.environ.get("GATEWAY_URL", ""))
    parser.add_argument("--timeout", type=float, default=float(os.environ.get("GATEWAY_TIMEOUT", "30")))
    args = parser.parse_args(argv)

    names = []
    for item in args.features:
        names.extend(part.strip() for part in item.split(",") if part.strip())

    if args.retrieval_dataset or args.ranked:
        if not (args.retrieval_dataset and args.ranked):
            print("检索打分需要同时提供 --retrieval-dataset 和 --ranked", file=sys.stderr)
            return 2
        retrieval = score_files(args.retrieval_dataset, args.ranked)
        print(json.dumps({key: retrieval[key] for key in ("cases", "scored", "missing", "recall_at_5", "mrr", "forbidden_hits")}, ensure_ascii=False))
        if not names:
            return 0

    if args.live and not args.gateway_url:
        print("真实网关需要环境变量 GATEWAY_URL 或 --gateway-url。不要把 Key 写进命令行。", file=sys.stderr)
        return 2
    if args.live:
        mode = "live"
    elif args.replay and not args.offline:
        mode = "replay"
    else:
        mode = "offline"
    recordings = load_recordings(args.replay) if args.replay else {}
    report = run_dataset(
        names,
        mode=mode,
        lite=args.lite,
        repeats=max(1, args.repeats),
        gateway_url=args.gateway_url or None,
        token=os.environ.get("GATEWAY_TOKEN", ""),
        timeout=args.timeout,
        recordings=recordings,
        replay_strict=mode == "replay",
    )
    report["by_feature"] = summarize_by_feature(report["cases"])
    report["run"] = {
        "mode": mode,
        "call_mode": "LIVE" if mode == "live" else "REPLAY",
        "billed": report["summary"]["billed_calls"] > 0,
        "features": names,
        "note": "REPLAY（内置夹具或录制）不计费，不能当作模型质量分。",
    }
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    _print_human(report)
    if args.strict and strict_failures(report):
        for item in strict_failures(report):
            print("STRICT " + item, file=sys.stderr)
        return 1
    if any(row.get("error") == "REPLAY_MISS" for row in report["cases"]):
        return 1
    return 0


def _print_human(report: dict) -> None:
    summary = report["summary"]
    run = report["run"]
    print(
        f"模式 {run['mode']}  call_mode={run['call_mode']}  计费调用 {summary['billed_calls']}  "
        f"费用 {summary['cost_cny']} 元"
    )
    print(
        f"用例 {summary['cases']}  通过率 {summary['pass_rate']}  "
        f"Schema 合规率 {summary['schema_rate']}  安全失败 {summary['safety_failures']}"
    )
    print(
        f"token 输入 {summary['prompt_tokens']} 输出 {summary['completion_tokens']}"
        f"{'（估算）' if summary['token_estimated'] else ''}  "
        f"耗时 ms p50 {summary['latency_ms']['p50']} p95 {summary['latency_ms']['p95']}"
    )
    if summary["rule_failures"]:
        print("规则失败分布 " + json.dumps(summary["rule_failures"], ensure_ascii=False))
    for feature, item in report["by_feature"].items():
        print(
            f"- {feature}: 通过率 {item['pass_rate']}  Schema {item['schema_rate']}  "
            f"回放 {item['replay_calls']}"
        )


if __name__ == "__main__":
    raise SystemExit(main())
