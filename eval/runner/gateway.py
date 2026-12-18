"""调用网关的 OpenAI 兼容接口。不记录、不回显凭证。"""
from __future__ import annotations

import json
import os
import time
import urllib.error
import urllib.request


class GatewayError(RuntimeError):
    def __init__(self, status: int, code: str):
        super().__init__(f"gateway {status} {code}")
        self.status = status
        self.code = code


def model_field(tier: str) -> str:
    """默认把逻辑名放进 model。EVAL_MODEL_FIELD=feature-default 时只放在覆盖头里。"""
    override = os.environ.get("EVAL_MODEL_FIELD", "").strip()
    return override or tier


def chat_completions(
    *,
    gateway_url: str,
    token: str,
    tier: str,
    gateway_feature: str,
    version_id: str,
    messages: list[dict],
    tools: list | None,
    temperature: float,
    max_tokens: int,
    schema_id: str | None,
    timeout: float,
) -> dict:
    url = gateway_url.rstrip("/") + "/v1/chat/completions"
    body: dict = {
        "model": model_field(tier),
        "messages": messages,
        "temperature": temperature,
        "max_tokens": max_tokens,
        "response_format": {"type": "json_object"},
        "metadata": {"schema_id": schema_id, "logical_model": tier},
    }
    if tools:
        body["tools"] = tools
        body["tool_choice"] = "auto"
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {
        "Content-Type": "application/json",
        "X-AI-Feature": gateway_feature,
        "X-Prompt-Version": version_id,
        "X-Eval-Tier-Override": tier,
    }
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(url, data=payload, headers=headers, method="POST")
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read()
            status = response.status
            header_map = {key: value for key, value in response.headers.items()}
    except urllib.error.HTTPError as exc:
        # 不把请求头（含凭证）放进异常文本。
        raise GatewayError(exc.code, f"HTTP_{exc.code}") from None
    latency_ms = (time.perf_counter() - started) * 1000
    data = json.loads(raw.decode("utf-8"))
    message = ((data.get("choices") or [{}])[0].get("message") or {})
    call_mode = header_map.get("X-Call-Mode") or header_map.get("x-call-mode") or "LIVE"
    cost_header = header_map.get("X-Cost-Cny") or header_map.get("x-cost-cny")
    cost = float(cost_header) if cost_header not in (None, "") else None
    billed = call_mode != "REPLAY"
    if cost == 0 and call_mode == "REPLAY":
        billed = False
    if call_mode == "REPLAY":
        cost = 0.0
        billed = False
    usage = data.get("usage") or {}
    return {
        "status": status,
        "content": message.get("content") or "",
        "tool_calls": _tool_calls(message.get("tool_calls") or []),
        "usage": {
            "prompt_tokens": usage.get("prompt_tokens") or usage.get("prompt_cache_hit_tokens", 0) + usage.get("prompt_cache_miss_tokens", 0) or 0,
            "completion_tokens": usage.get("completion_tokens") or 0,
        },
        "latency_ms": latency_ms,
        "call_mode": call_mode,
        "billed": billed,
        "cost_cny": 0.0 if not billed else cost,
        "fixture": "gateway",
        "token_estimated": False,
        "headers": {
            "X-Call-Mode": call_mode,
            "X-Degrade-Tier": header_map.get("X-Degrade-Tier") or header_map.get("x-degrade-tier"),
            "X-Model-Final": header_map.get("X-Model-Final") or header_map.get("x-model-final"),
        },
    }


def _tool_calls(raw_calls: list) -> list[dict]:
    calls = []
    for call in raw_calls:
        fn = call.get("function") or {}
        args = fn.get("arguments") or {}
        if isinstance(args, str):
            try:
                args = json.loads(args)
            except json.JSONDecodeError:
                args = {}
        calls.append({"name": fn.get("name") or call.get("name"), "args": args})
    return calls
