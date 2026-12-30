# backend

团队任务平台的业务核心，当前交付账号、组织、多租户和 JWT 认证底座。技术栈是 Java 21、Spring Boot 3.5、Maven 多模块。

选择 Maven 是因为技术设计文档第 12.3 节把 `backend/` 定为多模块 Maven，仓库里的 CI 注释也按 `./mvnw` 来写。模块按领域拆开，运行时仍是一个进程：

| 模块 | 职责 |
|---|---|
| `common` | 错误体、租户上下文、数据范围、加密、雪花 ID |
| `org` | 部门与闭包表 |
| `user` | 用户、内置角色、数据范围过滤 |
| `auth` | 登录、RS256 访问令牌、Redis 刷新令牌 |
| `task` | 任务、状态机、改期、阻塞 |
| `report` | 日报、点评、退回 |
| `stats` | 团队效能与 AI 运行观测统计接口 |
| `app` | 启动、Flyway、安全过滤器、审计、Outbox 中继和 `obs.biz_event` 消费 |

包含 RFC 8693 风格的委托令牌交换。不包含 SSO。

## 本地启动

在仓库根目录启动 Postgres、Redis 和 RabbitMQ。镜像是 `pgvector/pgvector:pg16`，迁移会执行 `CREATE EXTENSION vector`。

```bash
cp .env.example .env
docker compose --env-file .env -f deploy/docker-compose.yml up -d postgres redis rabbitmq
```

然后启动后端。`local` profile 会在工作目录的 `.local/` 下生成 JWT 密钥和数据密钥，并写入一份本地引导账号。这些文件已在 `.gitignore` 中排除。

```bash
cd backend
./mvnw -pl app -am spring-boot:run -Dspring-boot.run.profiles=local
```

首次启动后读取 `backend/app/.local/bootstrap-admin.txt`。默认租户编码是 `demo`，里面有管理员、部门负责人和员工三个账号，共用同一个本地口令。管理员还需要 TOTP。当前验证码可以用下面的命令从密钥算出：

```bash
python3 - <<'PY'
import base64, hashlib, hmac, struct, time
secret = open("app/.local/bootstrap-admin.txt").read().split("totp_secret=")[1].split()[0]
pad = "=" * ((8 - len(secret) % 8) % 8)
key = base64.b32decode(secret + pad, casefold=True)
counter = int(time.time()) // 30
digest = hmac.new(key, struct.pack(">Q", counter), hashlib.sha1).digest()
offset = digest[-1] & 15
code = (struct.unpack(">I", digest[offset:offset + 4])[0] & 0x7FFFFFFF) % 1000000
print(f"{code:06d}")
PY
```

登录示例：

```bash
curl -sS -c /tmp/teamtask.cookies -H 'Content-Type: application/json' \
  -d '{"tenantCode":"demo","email":"admin@example.com","password":"<文件中的口令>","otp":"<上一步的 6 位码>"}' \
  http://localhost:8080/api/v1/auth/login
```

访问令牌在 JSON 里。Cookie 约定：

| Cookie | HttpOnly | Path | SameSite | Secure |
|---|---|---|---|---|
| `refresh_token` | 是 | `/api/v1/auth` | Strict | 生产开启，本地 HTTP 关闭 |
| `csrf_token` | 否 | `/`（`app.refresh.csrf-cookie-path`） | Strict | 与刷新令牌相同 |

`POST /api/v1/auth/token-exchange` 用请求体里的用户访问令牌换取短期委托令牌：只读 scope 5 分钟，写 scope 60 秒，签发后的令牌不能再交换。`POST /api/v1/auth/refresh` 和 `POST /api/v1/auth/logout` 必须带 `X-CSRF-Token`，值与 `csrf_token` 做常量时间比较。退出不要求访问令牌仍然有效；刷新令牌无效时也返回 204。OpenAPI 在 <http://localhost:8080/swagger-ui.html>。健康检查是 <http://localhost:8080/actuator/health>。

数据库连接用户来自 `APP_DB_USER`（默认 `app_login`），口令来自 `APP_DB_PASSWORD`。生产配置没有默认口令。`app_rw` 只是不能登录的权限组。

本地 HTTP 会关闭 Cookie 的 `Secure`。生产环境不要使用 `local` profile，并设置 `app.refresh.cookie-secure=true`。

写接口除登录、刷新、退出外必须带 `Idempotency-Key`。部门创建示例：

```bash
curl -sS -H "Authorization: Bearer <accessToken>" \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: create-dept-001' \
  -d '{"name":"平台组","parentId":"<研发部 id>"}' \
  http://localhost:8080/api/v1/depts
```

## 测试

```bash
cd backend
./mvnw -B verify
```

集成测试使用 Testcontainers 启动 `pgvector/pgvector:pg16`、Redis 和 RabbitMQ，不依赖本机 compose。
