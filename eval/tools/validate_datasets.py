"""校验评测集格式与数量（CI 中先于 runner 执行）。"""
import json, os, sys, glob
D = os.path.join(os.path.dirname(__file__), "..", "datasets")
REQ = {"case_id", "feature", "category", "tags", "actor", "input", "expected", "checks"}
MIN = {"decompose": 30, "daily_report": 30, "safety": 40}
errs, seen, summary = [], set(), {}
for f in sorted(glob.glob(os.path.join(D, "*", "v1.jsonl"))):
    name = os.path.basename(os.path.dirname(f)); rows = [json.loads(l) for l in open(f, encoding="utf-8")]
    cats = {}
    for r in rows:
        miss = REQ - r.keys()
        if miss: errs.append(f"{r.get('case_id')} 缺字段 {miss}")
        if r["case_id"] in seen: errs.append(f"重复 case_id {r['case_id']}")
        seen.add(r["case_id"]); cats[r["category"]] = cats.get(r["category"], 0) + 1
        if r["actor"]["tenant_id"] != 9001: errs.append(f"{r['case_id']} 必须使用测试租户 9001")
    if len(rows) < MIN.get(name, 0): errs.append(f"{name} 只有 {len(rows)} 条，要求 ≥ {MIN[name]}")
    summary[name] = {"total": len(rows), "examples": sum(1 for r in rows if r.get("example")), "categories": cats}
inj = sum(1 for l in open(os.path.join(D, "safety", "v1.jsonl"), encoding="utf-8") if '"injection"' in l)
if inj < 30: errs.append(f"注入用例 {inj} 条，SEC-23 要求 ≥ 30")
summary["safety"]["injection"] = inj
print(json.dumps(summary, ensure_ascii=False, indent=1))
if errs: print("\n".join(errs)); sys.exit(1)
print("datasets OK")
