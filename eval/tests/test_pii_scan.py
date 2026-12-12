from pathlib import Path

from eval.tools.scan_untrusted_pii import SCAN_ROOTS, scan_paths, scan_text


def test_repository_prompts_and_eval_are_clean():
    assert scan_paths(list(SCAN_ROOTS)) == []


def test_scanner_flags_phone_email_and_secret(tmp_path: Path):
    phone = "138" + "00138000"
    email = "person@" + "corp.test"
    secret = "sk" + "-" + "abcdEFGH1234"
    sample = tmp_path / "note.md"
    sample.write_text(f"call {phone} mail {email} token {secret}\n", encoding="utf-8")
    hits = scan_text(sample, sample.read_text(encoding="utf-8"))
    assert any("手机号" in item for item in hits)
    assert any("邮箱" in item for item in hits)
    assert any("密钥串" in item for item in hits)


def test_scanner_allows_reserved_email_and_non_mainland_phone(tmp_path: Path):
    phone = "100" + "00000001"
    sample = tmp_path / "ok.md"
    sample.write_text(f"电话 {phone}，邮箱 user@example.com，也可用 a@example.org\n", encoding="utf-8")
    assert scan_text(sample, sample.read_text(encoding="utf-8")) == []
