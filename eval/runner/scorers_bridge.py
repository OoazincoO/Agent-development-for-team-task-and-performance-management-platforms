"""把 eval/scorers 加进导入路径。这些模块不是包，保持原文件不动。"""
from __future__ import annotations

import sys

from eval.runner.catalog import SCORERS

sys.path.insert(0, str(SCORERS))

from judge_codes import DIMENSIONS, REASON_CODES, sanitize_judge_output  # noqa: E402
from rule_checks import retrieval_metrics, run_checks  # noqa: E402


def reason_codes(feature: str) -> tuple[str, ...]:
    return REASON_CODES[feature]
