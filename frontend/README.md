# frontend

团队任务与效能管理平台的 Vue 3 前端。本期包含可运行工程、登录页，以及按状态分列的任务看板拖拽原型。

技术栈：Vue 3、TypeScript、Vite、Element Plus、Pinia、Vue Router、ECharts、vue-draggable-plus。AI 生成的 Markdown 若要渲染，走 `src/components/markdown/SafeMarkdown.vue`（markdown-it + DOMPurify）。ESLint 把 `vue/no-v-html` 设为 error。

登录和刷新的路径、字段对齐 `feat/backend-foundation`（PR #7）的认证接口。任务模块后端还没有，看板走 mock，路径按技术设计的 `/api/v1/tasks`。

## 环境

- Node.js 22
- npm。CI 使用 `npm ci`。也可以用 pnpm 安装并启动，但不要提交另外生成的锁文件。

## 安装和启动

```bash
cd frontend
npm ci
npm run dev
```

浏览器打开终端里的地址，一般是 <http://localhost:5173>。`npm run dev` 会读取已提交的 `.env.development`：单租户，租户编码是 `demo`，登录页只显示邮箱和密码。请求体仍然带 `tenantCode`。

当前部署是单租户。需要改回多租户输入框时，在 `.env.local` 里设置 `VITE_MULTI_TENANT=true`。`VITE_DEFAULT_TENANT_CODE` 会预填输入框，可以留空。

```bash
cp .env.example .env.local
```

`.env.local` 只留在本机。不要写入真实口令或令牌。

生产构建不会读取 `.env.development`。单租户且没有 `VITE_DEFAULT_TENANT_CODE` 时，`npm run dev`、`npm run build` 和 `npm run preview` 会直接失败，不会发出空的租户编码。本地构建示例：

```bash
VITE_MULTI_TENANT=false VITE_DEFAULT_TENANT_CODE=demo npm run build
```

| 命令                | 作用                        |
| ------------------- | --------------------------- |
| `npm run dev`       | 开发服务器（含 mock）       |
| `npm run build`     | 类型检查并构建              |
| `npm run preview`   | 预览构建结果（同样挂 mock） |
| `npm run lint`      | ESLint                      |
| `npm test`          | 单租户 / 多租户登录单测     |
| `npm run typecheck` | `vue-tsc`                   |
| `npm run format`    | Prettier                    |

## 演示账号

口令是公开演示值 `demo-pass`，只为满足后端「至少 8 位」的校验。

| 租户   | 邮箱                   | 密码        | 身份           |
| ------ | ---------------------- | ----------- | -------------- |
| `demo` | `employee@example.com` | `demo-pass` | 员工林晓       |
| `demo` | `leader@example.com`   | `demo-pass` | 研发部主管周衡 |

`admin@example.com` 在后端需要 TOTP。本期 mock 会返回「需要二次验证」，不能用它进看板。

连续 5 次密码错误锁定 15 分钟。第 3 次失败起要验证码，验证码来自 `GET /api/v1/auth/captcha`。重启 `npm run dev` 会清掉锁定和任务改动。

## 看板怎么试

五列：待开始 → 进行中 → 待验收 → 已完成 → 已关闭。

员工 `employee@example.com`：

- 「整理迭代任务字段」拖到「进行中」：成功。
- 「自测看板拖拽回滚」拖到「已完成」：拒绝并回到原列，提示需创建人或主管验收。
- 「打通任务状态机」拖到「待验收」：拒绝，子任务还没完成。
- 「输出周报口径说明」拖到「已关闭」：拒绝。已完成是成功终态，不能关闭。

主管 `leader@example.com` 可以把未完成任务拖到「已关闭」，必须先选关闭原因。取消则卡片回到原列。已关闭的任务不能再拖走。

点击卡片打开只读详情。

## 登录态

和 PR #7 的认证约定一致：

- 登录页默认隐藏租户编码。`VITE_MULTI_TENANT=true` 时重新显示，并用 `VITE_DEFAULT_TENANT_CODE` 预填。
- `POST /api/v1/auth/login` 请求体仍是 `{ tenantCode, email, password, captchaId?, captchaCode?, otp? }`。单租户时 `tenantCode` 来自 `VITE_DEFAULT_TENANT_CODE`。
- 响应体是 `{ accessToken, tokenType, expiresIn, user }`。`user` 字段与 `GET /api/v1/auth/me` 相同：`id`、`name`、`tenantId`、`deptId`、`status`、`roles`、`permissions`、`dataScope`、`platformAdmin`。
- 访问令牌只放在 Pinia 内存，不写 `localStorage` / `sessionStorage`。
- `refresh_token` 是 HttpOnly、SameSite=Strict Cookie，路径 `/api/v1/auth`。本地 HTTP 不加 `Secure`，和生产 `local` profile 一样；https 才加。
- `csrf_token` 不是 HttpOnly。刷新和退出要带请求头 `X-CSRF-Token`，值与这个 Cookie 相同。mock 把它的路径设成 `/`，否则看板页面读不到。后端目前把两个 Cookie 都放在 `/api/v1/auth`，对接时需要把 CSRF Cookie 的路径放宽到 `/`，或者另给前端一个可读的 CSRF 值。
- 刷新页面后访问令牌丢失，路由会调用 `POST /api/v1/auth/refresh`。mock 会轮换刷新令牌；旧令牌再使用会作废整条令牌族。
- 登录、刷新、退出不带 `Idempotency-Key`。任务状态迁移必须带。

## 对接时要换掉的 mock

mock 在 `frontend/mock/`，只挂在 Vite dev / preview 上，不会打进页面包。

1. `.env.local` 设置 `VITE_USE_MOCK=false`，`API_PROXY_TARGET=http://localhost:8080`。
2. 登录、刷新、退出、`/auth/me`、`/auth/captcha` 可以直接对 PR #7 的后端。前端存储方式不用改。
3. 任务接口后端还没有。mock 按技术设计提供：
   - `GET /api/v1/tasks/board?dim=status`
   - `GET /api/v1/tasks/{id}`
   - `POST /api/v1/tasks/{id}/actions/{start|submit|accept|reject|reopen|close}`
4. 迁移请求体是 `{ version, toStatus, reason?, closeReason? }`。`closeReason` 对应领域字段 `close_reason`，取值：`REQUIREMENT_CANCELLED`、`DUPLICATE`、`INVALID`、`MERGED`、`ABANDONED`。
5. 没有对应动作的拖拽会请求 `actions/unsupported`，后端没有这个动作。对接时可以只发状态机允许的 action；非法迁移返回 409，前端会按 `message` 回滚。
6. 错误体是 `{ code, message, traceId, details }`。`details` 是 `{ field, message }[]`。

## 本期没有做

- 真实验证码强度、管理员 TOTP、OIDC、RS256 签名
- 按负责人泳道、筛选、虚拟滚动、编辑表单、任务时间线、部门数据范围
- 图表页。`echarts` 已安装，本期没有页面引用它
- AI 对话界面
