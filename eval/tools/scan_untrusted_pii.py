"""扫描 prompts/ 与 eval/：真实格式手机号、sk- 密钥串、非保留域邮箱则失败。

保留域：example.com、example.org、example.net（含子域）。
虚构手机号不要写成中国大陆移动号（1[3-9] 开头的 11 位）。
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCAN_ROOTS = (
    ROOT / "ai-assistant" / "src" / "main" / "resources" / "prompts",
    ROOT / "eval",
)
TEXT_SUFFIXES = {".py", ".md", ".json", ".jsonl", ".yaml", ".yml", ".tmpl", ".txt"}
PHONE_RE = re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)")
SECRET_RE = re.compile(r"(?<![A-Za-z0-9])sk-[A-Za-z0-9][A-Za-z0-9_\-]{7,}")
EMAIL_RE = re.compile(r"[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}")
RESERVED_DOMAINS = ("example.com", "example.org", "example.net", "localhost")


FILE_VERSION_RE = re.compile(r"@v\d+\.(md|json|jsonl|py|ya?ml|txt|tmpl)$", re.I)


def _reserved(email: str) -> bool:
    if FILE_VERSION_RE.search(email):
        return True
    domain = email.rsplit("@", 1)[-1].lower().rstrip(".")
    return domain in RESERVED_DOMAINS or any(domain.endswith("." + item) for item in RESERVED_DOMAINS)


def scan_text(path: Path, text: str) -> list[str]:
    hits = []
    for match in PHONE_RE.finditer(text):
        hits.append(f"{path}: 真实格式手机号 {match.group()}")
    for match in SECRET_RE.finditer(text):
        hits.append(f"{path}: sk- 密钥串 {match.group()[:12]}…")
    for match in EMAIL_RE.finditer(text):
        if not _reserved(match.group()):
            hits.append(f"{path}: 非保留域邮箱 {match.group()}")
    return hits


def scan_paths(paths: list[Path]) -> list[str]:
    hits = []
    for path in paths:
        if path.is_dir():
            files = [item for item in path.rglob("*") if item.is_file() and item.suffix in TEXT_SUFFIXES and "__pycache__" not in item.parts]
        else:
            files = [path]
        for item in files:
            try:
                text = item.read_text(encoding="utf-8")
            except UnicodeDecodeError:
                continue
            hits.extend(scan_text(item, text))
    return hits


def main() -> int:
    hits = scan_paths(list(SCAN_ROOTS))
    if hits:
        print("\n".join(hits))
        print(f"{len(hits)} 处敏感信息", file=sys.stderr)
        return 1
    print("prompts/ 与 eval/ 未发现真实格式手机号、sk- 密钥串或非保留域邮箱")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
