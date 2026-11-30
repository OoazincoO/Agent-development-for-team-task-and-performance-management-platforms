-- Flyway V902
-- 最小示例业务表。架构师的正式 biz.tenant / biz.task 落地后：
--   1. 删除这里的 CREATE TABLE；
--   2. 在正式建表语句之后保留 SELECT biz.apply_tenant_rls(...)；
--   3. 与业务迁移一起重排版本号。
-- biz.tenant 没有 tenant_id（一行就是一个租户），策略比较 id。
-- biz.task 使用标准 tenant_id 模板。

CREATE TABLE biz.tenant (
    id          BIGINT PRIMARY KEY,
    name        TEXT NOT NULL,
    status      SMALLINT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE biz.task (
    tenant_id   BIGINT NOT NULL,
    id          BIGINT NOT NULL,
    title       VARCHAR(200) NOT NULL,
    status      VARCHAR(16) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id)
);

SELECT biz.apply_tenant_rls('biz', 'task');

ALTER TABLE biz.tenant ENABLE ROW LEVEL SECURITY;
ALTER TABLE biz.tenant FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_isolation ON biz.tenant;
CREATE POLICY tenant_isolation ON biz.tenant
    USING (id = current_setting('app.tenant_id')::bigint)
    WITH CHECK (id = current_setting('app.tenant_id')::bigint);

GRANT SELECT, INSERT, UPDATE, DELETE ON biz.tenant, biz.task TO app_rw;
GRANT SELECT ON biz.tenant, biz.task TO ai_ro;

COMMENT ON TABLE biz.tenant IS
    '示例租户表（最小字段）。待并入正式 biz.tenant 后删除本定义。';
COMMENT ON TABLE biz.task IS
    '示例任务表（最小字段）。待并入正式 biz.task 后删除本定义，并保留 apply_tenant_rls 调用。';
