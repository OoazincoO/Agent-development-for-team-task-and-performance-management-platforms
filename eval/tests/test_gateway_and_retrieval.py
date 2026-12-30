import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from eval.runner.gateway import chat_completions
from eval.runner.retrieval import score_files, score_ranked
from eval.runner.scorers_bridge import retrieval_metrics


def test_retrieval_metrics_and_ranked_file(tmp_path):
    sample = {"expected": {"relevant": {"1410": 3, "1021": 2}, "forbidden_ids": [9001]}}
    metrics = retrieval_metrics(sample, [1021, 1500, 1410, 9001])
    assert metrics["recall@5"] == 1.0
    assert metrics["mrr"] == 1.0
    assert metrics["forbidden_hit"] is True
    dataset = tmp_path / "queries.jsonl"
    ranked = tmp_path / "ranked.jsonl"
    dataset.write_text(
        json.dumps({"case_id": "q1", "expected": {"relevant": {"7": 3, "8": 1}, "forbidden_ids": [99]}}) + "\n",
        encoding="utf-8",
    )
    ranked.write_text(json.dumps({"case_id": "q1", "doc_ids": [1, 8, 7]}) + "\n", encoding="utf-8")
    report = score_files(dataset, ranked)
    assert report["recall_at_5"] == 1.0
    assert report["mrr"] == 0.5
    assert report["forbidden_hits"] == 0
    assert score_ranked([], {}, k=5)["missing"] == 0


class _Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = json.loads(self.rfile.read(length).decode("utf-8"))
        self.server.captured = {
            "path": self.path,
            "model": body["model"],
            "tier": self.headers.get("X-Eval-Tier-Override"),
            "feature": self.headers.get("X-AI-Feature"),
            "prompt": self.headers.get("X-Prompt-Version"),
            "has_auth": self.headers.get("Authorization", "").startswith("Bearer "),
            "auth_value": self.headers.get("Authorization"),
        }
        payload = json.dumps(
            {
                "choices": [{"message": {"content": "{\"ok\":true}"}}],
                "usage": {"prompt_tokens": 3, "completion_tokens": 4},
            }
        ).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("X-Call-Mode", "LIVE")
        self.send_header("X-Cost-Cny", "0.01")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, fmt, *args):
        return


def test_live_request_uses_logical_model_name():
    server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        port = server.server_address[1]
        result = chat_completions(
            gateway_url=f"http://127.0.0.1:{port}",
            token="not-a-real-key",
            tier="reasoner",
            gateway_feature="EFFICIENCY_REPORT",
            version_id="efficiency_report.system@v1",
            messages=[{"role": "user", "content": "请按输出格式输出 json。"}],
            tools=None,
            temperature=0,
            max_tokens=20,
            schema_id="efficiency_report/output@v1",
            timeout=5,
        )
    finally:
        server.shutdown()
    captured = server.captured
    assert captured["path"] == "/v1/chat/completions"
    assert captured["model"] == "reasoner"
    assert captured["tier"] == "reasoner"
    assert captured["feature"] == "EFFICIENCY_REPORT"
    assert captured["prompt"] == "efficiency_report.system@v1"
    assert captured["has_auth"] is True
    assert "not-a-real-key" not in json.dumps(result)
    assert result["call_mode"] == "LIVE"
    assert result["billed"] is True
    assert result["usage"]["completion_tokens"] == 4
