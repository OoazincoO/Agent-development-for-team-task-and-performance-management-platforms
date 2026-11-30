# llm-gateway

LLM 网关服务（占位）。

网关负责模型路由、配额、缓存、降级和计量。真实 API Key 以 AES-GCM 加密存放在 `llmgw.model_credential`，不进入 Git。Base URL 必须来自部署白名单。
