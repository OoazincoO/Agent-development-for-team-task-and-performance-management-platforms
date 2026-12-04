-- 给 AI 助手的数据库角色 ai_rw 一条写审计的路径。
-- 角色由 PR #8 的 V1__ai_draft_and_trace.sql 创建（LOGIN，口令不进本仓库）。
-- 本迁移可能早于那份脚本执行，所以角色不存在时只建 NOLOGIN、NOBYPASSRLS 的空角色，不写口令。
-- #8 若后执行，其已有的 IF NOT EXISTS / ALTER ROLE 会把它改成 LOGIN 并设置口令，这里的授权保留。
-- 若 #8 先执行，这里看到角色已存在，不改 LOGIN 属性，只补授权。
-- 不授予 audit 下任何表或序列的 SELECT / INSERT / UPDATE / DELETE。

DO $body$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_rw') THEN
        CREATE ROLE ai_rw NOLOGIN NOBYPASSRLS;
    END IF;
END
$body$;

GRANT USAGE ON SCHEMA audit TO ai_rw;
GRANT EXECUTE ON FUNCTION audit.append_audit_log(
    bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
) TO ai_rw;

REVOKE ALL ON ALL TABLES IN SCHEMA audit FROM ai_rw;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA audit FROM ai_rw;
REVOKE EXECUTE ON FUNCTION audit.verify_hash_chain(bigint) FROM ai_rw;
REVOKE EXECUTE ON FUNCTION audit.assign_hash_chain() FROM ai_rw;
REVOKE EXECUTE ON FUNCTION audit.forbid_mutation() FROM ai_rw;
REVOKE EXECUTE ON FUNCTION audit.genesis_hash() FROM ai_rw;
REVOKE EXECUTE ON FUNCTION audit.row_hash(text, jsonb) FROM ai_rw;
REVOKE EXECUTE ON FUNCTION audit.canonical_payload(
    bigint, bigint, bigint, text, text, text, text, text, jsonb, text, text, text, bigint, text, text, text, timestamptz
) FROM ai_rw;
