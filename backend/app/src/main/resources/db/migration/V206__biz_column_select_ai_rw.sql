-- 给 AI 助手角色 ai_rw 读取账号状态和部门闭包所需的列级 SELECT。
-- 表属主是 app_owner。本迁移放在后端 Flyway 目录，由迁移用户执行。
-- 只授予下列列，不授予整表，也不授予 INSERT / UPDATE / DELETE。
-- 不把 ai_rw 加入 ai_ro，也不授予其它能读全部 biz 表的角色。
--
-- 两种执行顺序都不改 LOGIN：
-- 1. 后端先于 PR #8。V201 已在角色不存在时建成 NOLOGIN NOBYPASSRLS、不写口令。
--    这里若仍看不到角色，按同样属性补建；角色已存在则不执行 ALTER ROLE。
-- 2. PR #8 的 V1 先执行，ai_rw 已是 LOGIN 并带口令。这里只补授权，不改 LOGIN、口令或 BYPASSRLS。
--
-- biz.sys_user、biz.org_dept_closure、biz.org_dept 在 V1 已 FORCE ROW LEVEL SECURITY。
-- 策略 tenant_isolation 按 current_setting('app.tenant_id') 过滤，且不带 missing_ok。
-- 列权限不绕过该策略，ai_rw 仍然只能看到当前租户的行。

DO $body$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_rw') THEN
        CREATE ROLE ai_rw NOLOGIN NOBYPASSRLS;
    END IF;
END
$body$;

GRANT USAGE ON SCHEMA biz TO ai_rw;

REVOKE ALL ON TABLE biz.sys_user FROM ai_rw;
REVOKE ALL ON TABLE biz.org_dept_closure FROM ai_rw;
REVOKE ALL ON TABLE biz.org_dept FROM ai_rw;

GRANT SELECT (tenant_id, id, status, scope_ver, dept_id)
    ON TABLE biz.sys_user TO ai_rw;
GRANT SELECT (tenant_id, ancestor_id, descendant_id, depth)
    ON TABLE biz.org_dept_closure TO ai_rw;
GRANT SELECT (tenant_id, id, deleted)
    ON TABLE biz.org_dept TO ai_rw;
