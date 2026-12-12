# RLS 与审计链测试

本变更依赖 PR #7（`feat/backend-foundation`）先合入。底座迁移是 `V1__tenant_org_user.sql`，版本段 V1–V99 归底座，V100–V103 归指标表。安全迁移是 `V200__audit_append_only_hash_chain.sql`，放在 `backend/app/src/main/resources/db/migration/`，和底座用同一个 Flyway 目录。

`V200` 不重建 `audit.audit_log`，也不再建示例 `biz.tenant` / `biz.task`。审计表、租户表和 RLS 策略以 #7 的 V1 为准。`V200` 只把表所有者改为 `audit_owner`，加上只追加触发器，以及 `audit.append_audit_log` / `audit.verify_hash_chain`。

`V201` 给 AI 助手角色 `ai_rw` 授予 `USAGE ON SCHEMA audit` 和 `audit.append_audit_log` 的 `EXECUTE`。不授予审计表的读写。角色若尚不存在，这里先建成 `NOLOGIN NOBYPASSRLS`，不写口令；PR #8 后执行时会把它改成带口令的 `LOGIN`。

新业务表继续用 V1 那种写法：`ENABLE` + `FORCE ROW LEVEL SECURITY`，策略为 `tenant_id = current_setting('app.tenant_id')::bigint`，不带 `missing_ok`。不要再引入第二套模板函数。应用在事务开始时执行 `set_config('app.tenant_id', ?, true)`，也就是 `SET LOCAL`。

## 本地运行

需要带 pgvector 的 PostgreSQL 16，因为 V1 会 `CREATE EXTENSION vector`。下面的口令只给这个一次性容器用。

```bash
git fetch origin feat/backend-foundation

docker run -d --name teamtask-pg-security \
  -e POSTGRES_PASSWORD=local-demo-only \
  -e POSTGRES_USER=postgres \
  -e POSTGRES_DB=postgres \
  -p 5432:5432 \
  pgvector/pgvector:pg16

sudo apt-get install -y postgresql-client
python3 -m venv /tmp/teamtask-security-db
/tmp/teamtask-security-db/bin/pip install -r backend/src/test/security_db/requirements.txt

PGHOST=localhost PGPORT=5432 PGUSER=postgres PGPASSWORD=local-demo-only \
  /tmp/teamtask-security-db/bin/pytest -q backend/src/test/security_db
```

测试会先创建 `app_owner`、`auth_definer`、`app_rw`（与底座启动前的角色准备对应，测试库里的 `app_rw` 不设口令），再执行 V1，然后执行 V200。
