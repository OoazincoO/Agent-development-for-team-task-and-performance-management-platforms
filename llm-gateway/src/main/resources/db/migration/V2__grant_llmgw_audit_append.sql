-- 网关角色调用 backend V200 的 audit.append_audit_log。
-- CREATE ROLE 不能放进 Flyway 事务，所以不在这里建 llmgw_rw。
-- 角色和函数都已经存在时才 GRANT。缺任一项就跳过，避免网关迁移被底座尚未执行的 V200 挡住。
-- 不授予 audit 下任何表或序列的读写。

DO $body$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'llmgw_rw') THEN
        RAISE NOTICE 'role llmgw_rw does not exist; skip audit.append_audit_log grant';
        RETURN;
    END IF;
    IF to_regprocedure('audit.append_audit_log(bigint,bigint,text,text,bigint,text,text,text,jsonb,inet,text,text,bigint,text,text)') IS NULL THEN
        RAISE NOTICE 'audit.append_audit_log is absent; skip grant';
        RETURN;
    END IF;
    GRANT USAGE ON SCHEMA audit TO llmgw_rw;
    GRANT EXECUTE ON FUNCTION audit.append_audit_log(
        bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
    ) TO llmgw_rw;
    REVOKE ALL ON ALL TABLES IN SCHEMA audit FROM llmgw_rw;
    REVOKE ALL ON ALL SEQUENCES IN SCHEMA audit FROM llmgw_rw;
END
$body$;
