# ai-assistant

AI 助手服务的第一版骨架，覆盖 12 月 14 日原型里的任务拆解和日报草稿。

Spring Boot 3、Java 21、Maven。模型调用和业务写入都走接口：`mock`（默认，进程内）或 `http`（打到 llm-gateway / backend，测试里用 WireMock）。本服务不持有模型 API Key，也不连接业务库。

`http` 模式按 `docs/application/ai-assistant-接口契约-v1.md` 调用业务接口，并用 `POST /api/v1/auth/token-exchange` 换委托令牌。尚未合入的 4 个接口仍按契约路径调用：`GET /api/v1/me/day-activity`、`POST /api/v1/tasks/{parentId}/subtasks:batch`、`PUT /api/v1/reports/{date}/draft`、`POST /api/v1/tasks:batch-close`。接口缺失时返回明确失败，不伪造成功。

## 已经接通的接口

前缀 `/api/ai/v1`：

- `POST /split`：任务拆解，SSE
- `POST /daily-report/draft`：日报草稿，SSE
- `GET /drafts/{id}`、`POST /drafts/{id}/confirm`、`POST /drafts/{id}/discard`、`POST /drafts/{id}/revert`
- `GET /capabilities`

拆解硬超时 30 秒，日报 15 秒，流式空闲 5 秒。本地测试配置把这两个总超时收成 1.5 秒、空闲收成 400 毫秒。

Prompt 在 `src/main/resources/prompts/`。组装顺序是公共规则、功能指令、工具说明、稳定示例，最后才是本次数据。

## 本地运行

先起数据库。如果这台机器上已经有旧的 Postgres 数据卷，需要重建一次，初始化脚本才会创建 `ai_rw`：

```bash
cp .env.example .env
docker compose --env-file .env -f deploy/docker-compose.yml up -d --build postgres ai-assistant
```

只跑测试、不起服务：

```bash
cd ai-assistant
./mvnw verify
```

集成测试用 Testcontainers 起 PostgreSQL 16，并覆盖 RLS（别的租户查不到草稿，未设置 `app.tenant_id` 时查询报错）、SSE 的 `repairing`、空闲超时、总超时和简化模式。

演示令牌（用户 42，租户 1，部门 7）：

```bash
python3 ai-assistant/scripts/dev-token.py
```

拆解：

```bash
curl -N -H "Authorization: Bearer $(python3 ai-assistant/scripts/dev-token.py)" \
  -H 'Content-Type: application/json' -H 'Accept: text/event-stream' \
  -d '{"taskId":1001}' \
  http://localhost:8080/api/ai/v1/split
```

`local` 配置下可以用请求头 `X-Mock-Scenario` 看修复、超时和降级：`schema-repairing`、`repair-exhausted`、`idle-timeout`、`total-timeout`、`degrade-quota`、`no-activity`。`http` 模式会忽略这个头。

与真实后端联调时打开 `http` profile，并配置后端公钥，这样前端登录拿到的 RS256 访问令牌也能通过本服务校验：

```bash
cd ai-assistant
SPRING_PROFILES_ACTIVE=local,http \
AI_TOKEN_EXCHANGE_URL=http://localhost:8080/api/v1/auth/token-exchange \
JWT_PUBLIC_KEY_PATH=../backend/app/.local/jwt-public.pem \
LLM_GATEWAY_BASE_URL=http://localhost:8081 \
BUSINESS_API_BASE_URL=http://localhost:8080 \
./mvnw spring-boot:run
```

`AI_BUSINESS_MODE=http` 时必须提供 `AI_TOKEN_EXCHANGE_URL`，否则拒绝启动。

契约说明在 `docs/application/ai-assistant-接口契约-v1.md`。
