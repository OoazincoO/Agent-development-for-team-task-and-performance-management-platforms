# deploy

本目录的 Docker Compose **只用于本地开发和演示**，不是生产部署。

## 包含的组件

- PostgreSQL 16。pgvector 将在业务 schema 引入时启用；当前镜像是官方 `postgres:16`，还没有加载 vector 扩展
- Redis
- RabbitMQ（含管理界面端口）
- `llm-gateway`：用仓库里的 Dockerfile 构建。默认 `LLM_GATEWAY_UPSTREAM=mock`，不访问 DeepSeek。Compose 使用 `local,postgres` 和 `LLM_GATEWAY_AUTH_MODE=dev`，只为本地演示能启动。数据库迁移在网关启动时执行

`observability/` 留给以后的演示观测组件，目前没有服务定义。

## 启动

在仓库根目录执行：

```bash
cp .env.example .env
docker compose --env-file .env -f deploy/docker-compose.yml up -d
```

`.env.example` 和 compose 文件里的口令都是占位值 `local-demo-only`，只为了让本机容器能启动。真实模型 API Key 不写在这里，也不进入 Git；录入后以 AES-GCM 加密存放在 `llmgw.model_credential`。模型 Base URL 必须来自部署白名单，默认只有 `https://api.deepseek.com`。

不要把这份 compose 直接拿到生产环境使用，也不要向其中写入真实密钥。
