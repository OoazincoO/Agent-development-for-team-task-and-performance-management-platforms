# RLS 与审计链测试

数据库迁移放在 `backend/src/main/resources/db/migration/`，版本从 `V900` 起，避免和正在并行初始化的业务迁移撞号。合并前可以和架构师一起重排版本号。迁移里没有登录用户，也没有口令。

## 本地运行

准备一个空的 PostgreSQL 16。下面的口令只给这个一次性容器用，不要拿去当生产口令。

```bash
docker run -d --name teamtask-pg-security \
  -e POSTGRES_PASSWORD=local-demo-only \
  -e POSTGRES_USER=postgres \
  -e POSTGRES_DB=postgres \
  -p 5432:5432 \
  postgres:16

sudo apt-get install -y postgresql-client
python3 -m venv /tmp/teamtask-security-db
/tmp/teamtask-security-db/bin/pip install -r backend/src/test/security_db/requirements.txt

PGHOST=localhost PGPORT=5432 PGUSER=postgres PGPASSWORD=local-demo-only \
  /tmp/teamtask-security-db/bin/pytest -q backend/src/test/security_db
```

测试会自己建库 `teamtask_security`，按文件名顺序执行 `V900` 及以后的 SQL，再删掉测试库和测试登录角色。CI 里的 `security-db-tests` 用同样的 `postgres:16` 服务容器跑这组测试，不改变 `verify-skeleton`。

## 新表怎么套用 RLS

业务表要有 `tenant_id BIGINT NOT NULL`，主键以 `tenant_id` 开头。建表之后调用：

```sql
SELECT biz.apply_tenant_rls('biz', 'your_table');
```

这会执行 `ENABLE ROW LEVEL SECURITY`、`FORCE ROW LEVEL SECURITY`，并创建策略：

```sql
tenant_id = current_setting('app.tenant_id')::bigint
```

这里不带 `missing_ok`。事务里没有 `SET LOCAL app.tenant_id` 时，查询和写入直接报错，不会返回空结果，也不会返回全部租户。新会话上报 `42704`（参数未定义）。自定义参数在 `SET LOCAL` 回滚之后会变成空字符串，随后的 `::bigint` 报 `22P02`。两种都是失败关闭。每个事务都要重新 `SET LOCAL`，不能依赖上一个事务留下的值。

应用连接使用部署时另建的登录用户，并 `GRANT app_rw TO` 那个用户。每个业务事务开始时：

```sql
SET LOCAL app.tenant_id = '<从令牌解析出的租户>';
```

用 `SET LOCAL`，连接归还连接池后不会把租户留到下一个事务。`ai_ro` 只读，`obs_ops` 默认不授权业务表。四个组角色都是 `NOLOGIN`、`NOBYPASSRLS`。

静态检查会扫描迁移目录：带 `tenant_id` 的表必须能看到上述 ENABLE、FORCE 和策略，或者对标准 `tenant_id` 列调用了 `biz.apply_tenant_rls`。策略里如果写成 `current_setting('app.tenant_id', true)`，检查失败。

`biz.tenant` 没有 `tenant_id`（一行就是一个租户），示例策略比较的是 `id`。`V902` 里的 `biz.tenant` 和 `biz.task` 只是最小示例，正式表落地后删掉这两段 `CREATE TABLE`，在正式建表语句后面保留 `apply_tenant_rls` 调用。

## 审计写入

业务事务里调用 `audit.append_audit_log(...)`。触发器会按租户 `pg_advisory_xact_lock(tenant_id)`，并覆盖 `prev_hash` 和 `hash`。不要自己填哈希。

每日校验调用 `audit.verify_hash_chain()`。这个函数的所有者必须是超级用户或单独的迁移角色，应用的四个角色不能拥有 `BYPASSRLS`。只有 `audit_owner` 可以执行它。
