-- 一次性角色脚本，不要放进 Flyway 目录。
-- CREATE ROLE 不能包在事务里，所以用 psql 的 \gexec 逐条执行。
-- 已存在的角色会跳过。这里不设置口令，也不建可登录账号。

SELECT format('CREATE ROLE %I NOLOGIN NOBYPASSRLS', name)
FROM (VALUES ('obs_owner'), ('tpm_app'), ('obs_etl'), ('obs_ops')) AS roles(name)
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = roles.name)
\gexec
