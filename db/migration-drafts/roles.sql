-- 一次性角色脚本，不要放进 Flyway 目录。
-- CREATE ROLE 不能包在事务里，所以用 psql 的 \gexec 逐条执行。
-- 已存在的角色会跳过。这里不设置口令，也不建可登录账号。
-- obs_ops 不在这里创建。V200__audit_append_only_hash_chain.sql 无条件 CREATE ROLE obs_ops，
-- 本脚本若先建出同名角色，后面的 V200 会失败。obs_ops 只由 V200 创建。
-- obs_owner、tpm_app、obs_etl 也可由 V202 在缺失时创建，属性同为 NOLOGIN NOBYPASSRLS。

SELECT format('CREATE ROLE %I NOLOGIN NOBYPASSRLS', name)
FROM (VALUES ('obs_owner'), ('tpm_app'), ('obs_etl')) AS roles(name)
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = roles.name)
\gexec
