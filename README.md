# 团队任务与效能管理平台 · 智能体开发

本仓库面向团队任务与效能管理平台的智能体开发。当前提交的是单体仓库骨架、演示用编排，以及团队已经确认的产品、架构、安全、可观测性与 AI 工程设计文档。Spring Boot 业务代码和 AI 服务由后续迭代在对应目录实现。Vue 前端已在 `frontend/` 提供可运行骨架、登录页和任务看板拖拽原型。

## 仓库地图

| 路径 | 内容 |
|---|---|
| `backend/` | Spring Boot 3 / Java 21 模块化单体。当前包含账号、组织、多租户和 JWT 底座 |
| `ai-assistant/` | AI 助手服务。拆解与日报草稿、草稿确认/撤销；提示词在 `src/main/resources/prompts/` |
| `llm-gateway/` | LLM 网关（Java 21 / Spring Boot 3）。默认 Mock，见该目录 README |
| `frontend/` | Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + ECharts + vue-draggable-plus。登录与任务看板原型见 `frontend/README.md` |
| `deploy/` | 演示用 Docker Compose。观测组件目录为 `deploy/observability/` |
| `eval/` | 评测数据集、评分器（`eval/scorers`）和数据集工具（`eval/tools`） |
| `docs/product/` | 产品需求 |
| `docs/architecture/` | 技术设计 |
| `docs/security/` | 安全与治理、安全验收标准 |
| `docs/observability/` | 效能度量与可观测性 |
| `docs/ai/` | 模型网关与评测 |
| `docs/application/` | AI 助手工具层编排与 RAG 检索 |

## 技术栈

- 后端：Java 21、Spring Boot 3。业务核心按模块化单体起步，AI 助手与 LLM 网关独立部署
- 前端：Vue 3、TypeScript、Vite、Element Plus、Pinia、ECharts、vue-draggable-plus
- 数据与中间件：PostgreSQL 16（pgvector 镜像，迁移中启用 vector 扩展）、Redis、RabbitMQ
- 模型访问：只经过 LLM 网关。真实 API Key 以 AES-GCM 加密存放在 `llmgw.model_credential`，不进入 Git；Base URL 必须来自部署白名单（默认 `https://api.deepseek.com`）
- 评测：`eval/` 中的数据集与 Python 评分器
- 持续集成：GitHub Actions（`.github/workflows/ci.yml`）

## 协作方式

- 默认分支是 `main`。功能、修复和文档都通过 Pull Request 合入
- 只使用 squash merge
- 提交说明使用 Conventional Commits，例如 `feat:`、`fix:`、`docs:`、`chore:`
- 分支前缀：`feat/`、`fix/`、`docs/`
- Pull Request 至少需要一名评审通过，并且 CI 通过
- `docs/security/**` 以及日后后端、网关里与安全相关的路径，在安全工程师的 GitHub handle 写入 `.github/CODEOWNERS` 之后由安全工程师评审。handle 就位之前不开启 Code Owners 强制评审

## 本地演示

`deploy/docker-compose.yml` 只给本地和演示使用，不是生产部署。用法见 `deploy/README.md`。本地配置从 `.env.example` 复制，不要把真实口令、私钥或 API Key 提交到仓库。
