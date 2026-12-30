# llm-gateway

LLM 网关的可运行骨架。技术栈与业务后端一致：Java 21、Spring Boot 3。默认 **Mock**，不调用 DeepSeek，也不需要 API Key。

本版覆盖：逻辑模型路由、OpenAI 兼容对话补全（含 SSE）、修复次数上限、401/402 不重试、DeepSeek / Mock / 回放三种 Provider、`llmgw.model_credential` 信封加密，以及 `obs.llm_usage` 最小落库。配额、缓存、熔断、完整 JSON Schema、JWT 和真实校验调用还没做，见文末。

## 本地启动（不需要数据库）

在 `llm-gateway/` 目录：

```bash
mvn -B verify
SPRING_PROFILES_ACTIVE=local mvn spring-boot:run
```

`local` / `test` profile 才允许 `auth-mode=dev`（见 `application-local.yml`）。默认 profile 或不写 `LLM_GATEWAY_AUTH_MODE` 时进程拒绝启动。

服务监听 `8081`。

```bash
curl -s localhost:8081/actuator/health
curl -s localhost:8081/v1/chat/completions \
  -H 'content-type: application/json' \
  -H 'X-AI-Feature: DECOMPOSE' \
  -d '{"model":"chat","messages":[{"role":"user","content":"你好"}]}'
curl -N localhost:8081/v1/chat/completions \
  -H 'content-type: application/json' \
  -H 'X-AI-Feature: DECOMPOSE' \
  -d '{"model":"chat","stream":true,"messages":[{"role":"user","content":"你好"}]}'
```

`model` 只能填逻辑名 `chat`、`reasoner`，或 `feature-default`（按 `X-AI-Feature` 取档位）。具体型号只出现在 `config/model-routing.yaml` 和响应头 `X-Model-Final`（例如 `chat:deepseek-flash`）。对话档请求体会显式带 `thinking.type=disabled`。

开发态鉴权只在 `local` / `test` profile 可用。对话接口没有 `Authorization` 时按租户 `1` 放行。管理接口要求 `X-Actor-Role: PLATFORM_ADMIN`，凭证写入的 `updated_by` 取 `Authorization: Bearer dev:<租户>:<部门>:<用户>:USER` 里的用户，请求体里的 `updated_by` 会被忽略。

## Mock 与真实调用

| 环境变量 | 默认 | 含义 |
|---|---|---|
| `LLM_GATEWAY_UPSTREAM` | `mock` | `mock` 返回模拟分片；`deepseek` 才访问上游 |
| `LLM_GATEWAY_CALL_MODE` | `LIVE` | 上游为 deepseek 时：`LIVE` / `RECORD` / `REPLAY_STRICT` / `REPLAY_FIRST`。上游为 mock 时计量记 `call_mode=MOCK` |
| `LLM_GATEWAY_MASTER_KEY` | 空 | Base64 编码的 32 字节主密钥。只有保存/解密凭证时需要 |
| `LLM_GATEWAY_BASE_URL_ALLOWLIST` | `https://api.deepseek.com` | Base URL 白名单，逗号分隔。不允许自由填写 |
| `SPRING_PROFILES_ACTIVE` | （空） | 落库要有 `postgres`。本地演示还要加上 `local`，否则不能用 `auth-mode=dev` |

Mock 模式下用户消息包含 `MOCK_INVALID_JSON` 且带 `metadata.schema_id` 时，模拟上游先返回空白，网关做一次 Schema 修复，流式响应里会先出现 `data: {"status":"repairing"}`。

切到真实调用（仍然不要把 Key 写进 Git）：

```bash
export LLM_GATEWAY_MASTER_KEY="$(openssl rand -base64 32)"
export LLM_GATEWAY_UPSTREAM=deepseek
export SPRING_PROFILES_ACTIVE=local,postgres
mvn spring-boot:run
```

`local` 与 `postgres` 要同时打开：`postgres` 才落库，`local` 才允许当前的 dev 鉴权。然后由 `PLATFORM_ADMIN` 调用。操作者来自令牌，不看来自体里的 `updated_by`：

```bash
curl -s -X PUT localhost:8081/admin/v1/model-settings/credential \
  -H 'content-type: application/json' \
  -H 'X-Actor-Role: PLATFORM_ADMIN' \
  -H 'Authorization: Bearer dev:1:-:42:USER' \
  -d '{"base_url":"https://api.deepseek.com","api_key":"<只在这次请求里出现>"}'
```

接口只回 `credential_id` 和掩码 `****` + 末 4 位，不回明文、密文或指纹。这个写接口只写入平台默认 Key（`tenant_id` 为空）。请求体或查询参数里带上其他 `tenant_id` / `scope` 会返回 400 `CREDENTIAL_SCOPE_NOT_ALLOWED`，不会新建或覆盖别的凭证。出站 HTTP 客户端固定 `Redirect.NEVER`，3xx 当作错误，不会跟着跳转把凭证再发出去。Mock 上游时，保存前的校验是桩：`sk-invalid…` 视为认证失败并保留旧 Key，`sk-nobalance…` 视为余额不足。`LLM_GATEWAY_UPSTREAM=deepseek` 时，保存前改为请求白名单内的 `GET /v1/models`。校验失败不会覆盖旧 Key。保存成功后进程内配置版本 `model_config_version` 加 1，下一次请求即用新 Key，不必重启。

改逻辑档位背后的型号（必须在 `model_allowlist` 里）同样会把版本加 1，对话档的思考开关保持关闭：

```bash
curl -s -X PUT localhost:8081/admin/v1/model-settings/tiers/chat \
  -H 'content-type: application/json' \
  -H 'X-Actor-Role: PLATFORM_ADMIN' \
  -d '{"model":"deepseek-v4-pro"}'
```

`config/model-routing.yaml` 里任一功能的 `repair_retries` 大于 1，或对话档打开思考，进程拒绝启动。`POST /v1/chat/completions/repair` 与同一次请求里的 Schema 修复合计超过 1 次时返回 `422 REPAIR_EXHAUSTED`。

## 数据库

迁移脚本：`src/main/resources/db/migration/V1__llmgw_credential_and_usage.sql`。

- Flyway 历史表是 `llmgw.flyway_history_llmgw`（`spring.flyway.default-schema=llmgw`、`spring.flyway.table=flyway_history_llmgw`），不使用默认的 `flyway_schema_history`，因此可以和后端底座的 `public.flyway_schema_history` 写在同一个库里。
- `llmgw.model_credential`：`tenant_id` 为空表示平台默认。API Key 用每行独立的 DEK 做 AES-256-GCM，DEK 再用环境变量里的主密钥包一层。`dek_ciphertext` 的前 12 字节是 DEK 的 GCM IV（设计表没有单独的 `dek_iv` 列）。
- 凭证新增、更换、吊销、校验失败都经 `CredentialAuditSink` 记录，含事件类型、结果、已认证操作者、凭证 ID、请求 ID、Key 末 4 位和时间。不记明文、密文或指纹。末四位为空也记，不抛异常。凭证接口还没有传入请求 ID 时，`request_id` 使用当前 trace id（事件上的 trace、MDC 的 `traceId`/`trace_id`，或请求头 `traceparent`）。`postgres` 模式以 `llmgw_rw` 调用 `audit.append_audit_log`，detail 只含 `key_last4`。函数要求 `p_tenant_id` 等于 `current_setting('app.tenant_id')`，`p_id` 由调用方提供。无库启动时仍写结构化日志。在真实认证接入之前，审计里的操作者来自未签名的 `dev:` 令牌，不可信。
- `llmgw.model_setting`：配置版本。
- `obs.llm_usage`：本版迁移是非分区表，字段按可观测文档 Q6 命名。不存 Key 明文、指纹或末四位。不设 `mode` 列；降级看 `degrade_reason`。写入 `logical_model` 时用大写（`CHAT`、`REASONER`、`RULE_TEMPLATE`），对外接口仍是小写 `chat` / `reasoner`。`call_mode=MOCK` 原样写入。写入分区表前会 `SET LOCAL app.tenant_id`。若后端已经先建了分区表，启动时调用 V207 的 `obs.park_llm_usage_for_gateway()` 让开，等 V1 跑完后确认 hold 存在、当前表是空的未分区表，再删表并调用 `obs.restore_llm_usage_hold()`，见 `LlmUsagePartitionHandoff`。生产连接使用最小权限角色 `llmgw_rw`。

`deploy/docker-compose.yml` 里的 `llm-gateway` 服务是本地演示：`SPRING_PROFILES_ACTIVE=local,postgres`，`LLM_GATEWAY_AUTH_MODE=dev`。生产配置不要加 `local`，也不要放宽非 local/test 对 dev 的拒绝。口令与 `.env.example` 一样只是本地占位。

## 测试

```bash
mvn -B verify
```

覆盖路由与 `model_config_version`、修复上限和 `REPAIR_EXHAUSTED`、401/402 不重试、Mock SSE、凭证响应不含明文，以及 Base URL 白名单。

## 尚未完成

- 委托令牌 RS256 / JWKS、`PLATFORM_ADMIN`、TOTP 二次验证。当前 `auth-mode=dev` 不能用于生产。
- 保存前对每个型号的 `max_tokens=1` 探测、余额轮询、401/402 后每 60 秒的恢复探测。
- Redis 配额、精确缓存、多副本 Pub/Sub。热加载目前是进程内立即换配置。
- 熔断、按功能的硬超时、成本守卫的拦截动作（字段 `cost_guard_triggered` 已落库，恒为 false）。
- 完整 JSON Schema、注入扫描、PII 脱敏、规则模板正文（失败时只返回降级错误码和响应头，模板由 AI 服务渲染）。
- Embedding / Rerank。
- `llm_usage` 按月分区、价格表、工作日历、节假日峰谷。当前峰谷只按上海时区的周一至周五 9–12 点与 14–18 点估算，价格是文档 §1.2 的暂定刊例，只在 `call_mode` 为 `LIVE` 或 `RECORD` 时计费。
- 录制库存对象存储。本版回放库只在进程内存里。
- 业务 Prometheus 指标与告警规则的对接。`/actuator/prometheus` 先暴露进程指标。
