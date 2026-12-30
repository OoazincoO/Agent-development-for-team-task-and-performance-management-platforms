# frontend

团队任务与效能管理平台的 Vue 3 前端。本期对接真实任务、日报、AI 助手和模型配置接口。

技术栈：Vue 3、TypeScript、Vite、Element Plus、Pinia、Vue Router、ECharts、vue-draggable-plus。AI 生成的 Markdown 若要渲染，走 `src/components/markdown/SafeMarkdown.vue`（markdown-it + DOMPurify）。ESLint 把 `vue/no-v-html` 设为 error。

登录和刷新的路径、字段对齐后端认证接口。任务看板默认请求 `/api/v1/tasks*`，日报走 `/api/v1/reports*`。

## 环境

- Node.js 22
- npm。CI 使用 `npm ci`。也可以用 pnpm 安装并启动，但不要提交另外生成的锁文件。

## 安装和启动

```bash
cd frontend
npm ci
npm run dev
```

浏览器打开终端里的地址，一般是 <http://localhost:5173>。`npm run dev` 默认 `VITE_USE_MOCK=false`，把 `/api` 代理到 `http://localhost:8080`，`/api/ai` 代理到 `http://localhost:8082`，`/admin` 代理到 `http://localhost:8081`。

只有显式设置 `VITE_USE_MOCK=true` 时，开发服务器才挂 mock。`vite preview` 和生产构建不挂 mock。

当前部署是单租户。需要改回多租户输入框时，在 `.env.local` 里设置 `VITE_MULTI_TENANT=true`。`VITE_DEFAULT_TENANT_CODE` 会预填输入框，可以留空。

```bash
cp .env.example .env.local
```

`.env.local` 只留在本机。不要写入真实口令、API Key 或令牌。

生产构建不会读取 `.env.development`。单租户且没有 `VITE_DEFAULT_TENANT_CODE` 时，`npm run dev`、`npm run build` 和 `npm run preview` 会直接失败，不会发出空的租户编码。本地构建示例：

```bash
VITE_MULTI_TENANT=false VITE_DEFAULT_TENANT_CODE=demo npm run build
```

| 命令                | 作用                        |
| ------------------- | --------------------------- |
| `npm run dev`       | 开发服务器（默认真接口）    |
| `npm run build`     | 类型检查并构建              |
| `npm run preview`   | 预览构建结果（不挂 mock，代理 `/api`、`/api/ai`、`/admin`） |
| `npm run lint`      | ESLint                      |
| `npm test`          | 单测                        |
| `npm run typecheck` | `vue-tsc`                   |
| `npm run format`    | Prettier                    |

## 真实接口

- 任务：`GET /api/v1/tasks/board?dim=status`、`GET/POST /api/v1/tasks`、`PATCH /api/v1/tasks/{id}`、`POST /api/v1/tasks/{id}/actions/{start|submit|accept|reject|reopen|close}`、`POST /api/v1/tasks/{id}/blocked`、`POST /api/v1/tasks/{id}/due-changes`、`POST /api/v1/due-changes/{id}/approve`
- 写请求带 `Idempotency-Key`。状态迁移和编辑带 `version`。409 会提示冲突并刷新。
- 数据范围过滤后，`parentTitle` 或 `childProgress` 可能为 `null`，界面按空值展示，不在前端重算范围外进度。
- 日报：`GET/POST /api/v1/reports`、`POST /api/v1/reports/{id}/submit|review|return`
- AI：`POST /api/ai/v1/split`、`POST /api/ai/v1/daily-report/draft`、草稿查询与确认。服务不可用或仍是 mock / 未配置模型密钥时，页面给出明确提示，不绕过登录。
- 模型配置：`GET/PUT /admin/v1/model-settings*`。只有 `platformAdmin` 能进入。保存后只显示 Key 末 4 位。

错误体是 `{ code, message, traceId, details }`。界面提示带追踪号，并区分 403/404/409/422。

## 登录态

- 登录页默认隐藏租户编码。`VITE_MULTI_TENANT=true` 时重新显示，并用 `VITE_DEFAULT_TENANT_CODE` 预填。
- `POST /api/v1/auth/login` 请求体仍是 `{ tenantCode, email, password, captchaId?, captchaCode?, otp? }`。
- 访问令牌只放在 Pinia 内存，不写 `localStorage` / `sessionStorage`。
- `refresh_token` 是 HttpOnly Cookie。刷新和退出带 `X-CSRF-Token`。
- 登录、刷新、退出不带 `Idempotency-Key`。任务和日报写请求必须带。
