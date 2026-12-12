#!/usr/bin/env python3
"""签发本地演示用的 HS256 用户令牌。只在 local/test 配置下有效，不是生产令牌。"""

import base64
import hashlib
import hmac
import json
import os
import time


def b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


secret = os.environ.get("AI_AUTH_HMAC_SECRET", "local-demo-only-auth-secret")
header = b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
payload = {
    "sub": int(os.environ.get("AI_DEV_USER", "42")),
    "tid": int(os.environ.get("AI_DEV_TENANT", "1")),
    "dept": int(os.environ.get("AI_DEV_DEPT", "7")),
    "role": os.environ.get("AI_DEV_ROLE", "EMPLOYEE"),
    "scopeVer": 1,
    "name": os.environ.get("AI_DEV_NAME", "张三"),
    "exp": int(time.time()) + 7200,
}
body = b64(json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode())
signing = f"{header}.{body}"
signature = b64(hmac.new(secret.encode(), signing.encode(), hashlib.sha256).digest())
print(f"{signing}.{signature}")
