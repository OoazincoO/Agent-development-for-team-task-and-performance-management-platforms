from judge_codes import REASON_CODES, DIMENSIONS, sanitize_judge_output

fails = 0
def expect(name, cond):
    global fails
    if not cond:
        fails += 1
        print("FAIL", name)

for f, codes in REASON_CODES.items():
    expect(f"{f} 5-8 codes", 5 <= len(codes) <= 8)
    expect(f"{f} codes unique", len(set(codes)) == len(codes))
    expect(f"{f} codes upper snake", all(c.isupper() or "_" in c for c in codes))

good = {"scores": {d: 4 for d in DIMENSIONS["DECOMPOSE"]}, "reasonCodes": ["MISSING_SUBTASK"]}
r = sanitize_judge_output("DECOMPOSE", good)
expect("good valid", r["valid"] and r["reasonCodes"] == ["MISSING_SUBTASK"] and r["dropped"] == 0)

leak = {"scores": {d: 3 for d in DIMENSIONS["EFFICIENCY_REPORT"]},
        "reasonCodes": ["FABRICATED_NUMBER", "张三绩效偏低", "MISSING_SUBTASK", "FABRICATED_NUMBER"],
        "rationale": "张三本周完成 3 个任务，明显落后", "summary": "引用原文"}
r = sanitize_judge_output("EFFICIENCY_REPORT", leak)
expect("unknown/foreign/dup codes dropped", r["reasonCodes"] == ["FABRICATED_NUMBER"])
expect("free text dropped", set(r) == {"scores", "reasonCodes", "dropped", "valid"} and "张三" not in str(r))
expect("dropped counted", r["dropped"] == 5)

bad_scores = {"scores": {"accuracy": 6, "conciseness": "5", "plan": True, "extra": 3}, "reasonCodes": []}
r = sanitize_judge_output("DAILY_REPORT", bad_scores)
expect("bad scores dropped", r["scores"] == {} and not r["valid"])

r = sanitize_judge_output("NLQ", "not json {")
expect("non-json invalid", not r["valid"] and r["reasonCodes"] == [])

r = sanitize_judge_output("RISK_ALERT", '{"scores":{"clarity":5,"actionability":2},"reasonCodes":["ACTION_NOT_ACTIONABLE"]}')
expect("json string ok", r["valid"] and r["reasonCodes"] == ["ACTION_NOT_ACTIONABLE"])

many = {"scores": {d: 2 for d in DIMENSIONS["DECOMPOSE"]}, "reasonCodes": list(REASON_CODES["DECOMPOSE"])}
r = sanitize_judge_output("DECOMPOSE", many)
expect("max 5 codes", len(r["reasonCodes"]) == 5)

if fails:
    raise SystemExit(f"{fails} judge-code tests failed")
print("all judge-code self tests passed")
