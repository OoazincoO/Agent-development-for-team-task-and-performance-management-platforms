-- V207：LLM 网关专用数据库角色 llmgw_rw，以及 AI 助手角色 ai_rw 写 obs 链路表所需的授权。
-- 排在 V206 之后。依赖 V202 创建的 obs_owner，以及 V204、V205 建好的 obs 分区表和属主。
-- 不写口令。登录口令由部署时在仓库外设置。

-- ---------------------------------------------------------------------------
-- 1. 角色
-- ---------------------------------------------------------------------------

-- llmgw_rw：LOGIN NOBYPASSRLS。已存在时不改 LOGIN、口令或 BYPASSRLS。
DO $body$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'llmgw_rw') THEN
        CREATE ROLE llmgw_rw LOGIN NOBYPASSRLS;
    END IF;
END
$body$;

-- ai_rw 可能由 PR #8 的 V1 创建。这里若看不到，按 V201、V206 的做法补建 NOLOGIN NOBYPASSRLS 的空角色。
DO $body$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_rw') THEN
        CREATE ROLE ai_rw NOLOGIN NOBYPASSRLS;
    END IF;
END
$body$;

-- ---------------------------------------------------------------------------
-- 2. schema 预先建好，属主是迁移用户，不归 llmgw_rw
-- ---------------------------------------------------------------------------

CREATE SCHEMA IF NOT EXISTS llmgw;
CREATE SCHEMA IF NOT EXISTS obs;

-- 交接函数以 obs_owner 身份执行。V202 只给 tpm_app、obs_etl、obs_ops 授了 obs 的 USAGE，没有给 obs_owner。
-- 表属主访问 schema 里的对象同样需要 USAGE，否则函数一执行就报 permission denied for schema obs。
-- ALTER TABLE ... RENAME 在 PostgreSQL 里还要求执行者对 schema 有 CREATE 权限，所以两项都给。
-- obs_owner 是 NOLOGIN，只能通过这两个固定表名的函数间接使用，llmgw_rw 不会因此获得建对象的能力。
GRANT USAGE, CREATE ON SCHEMA obs TO obs_owner;

-- ---------------------------------------------------------------------------
-- 3. llmgw_rw 的授权
-- ---------------------------------------------------------------------------

-- 网关 V1 开头是 CREATE SCHEMA IF NOT EXISTS llmgw / obs，Flyway 也会尝试建 schema。
-- PostgreSQL 执行 CREATE SCHEMA 时先检查数据库级 CREATE，schema 已存在也一样检查。
-- 所以必须给 llmgw_rw 数据库级 CREATE。范围：能在本库新建任意 schema，
-- 但拿不到已有 schema 里的任何数据，也拿不到已有 schema 的属主权限。
DO $body$
BEGIN
    EXECUTE format('GRANT CREATE ON DATABASE %I TO llmgw_rw', current_database());
END
$body$;

-- llmgw：Flyway 历史表 flyway_history_llmgw 和 V1 的表都建在这里。
GRANT USAGE, CREATE ON SCHEMA llmgw TO llmgw_rw;

-- 若 llmgw 下的表已经由别的用户建好（例如本地曾用超级用户启动网关），补上运行所需的读写。
-- 表由 llmgw_rw 自己建时它就是属主，这里的授权不改变属主。
DO $body$
DECLARE
    seq regclass;
BEGIN
    IF to_regclass('llmgw.model_credential') IS NOT NULL THEN
        GRANT SELECT, INSERT, UPDATE ON llmgw.model_credential TO llmgw_rw;
        seq := pg_get_serial_sequence('llmgw.model_credential', 'id');
        IF seq IS NOT NULL THEN
            EXECUTE format('GRANT USAGE, SELECT ON SEQUENCE %s TO llmgw_rw', seq);
        END IF;
    END IF;
    IF to_regclass('llmgw.model_setting') IS NOT NULL THEN
        -- 配置版本保存时会整表重写，所以需要 DELETE。
        GRANT SELECT, INSERT, UPDATE, DELETE ON llmgw.model_setting TO llmgw_rw;
    END IF;
    IF to_regclass('llmgw.flyway_history_llmgw') IS NOT NULL THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON llmgw.flyway_history_llmgw TO llmgw_rw;
    END IF;
END
$body$;

-- obs：网关先于后端启动时，V1 要在 obs 下建最小的 obs.llm_usage，所以给 CREATE。
-- 上线前再评估是否收回 obs 的 CREATE。
GRANT USAGE, CREATE ON SCHEMA obs TO llmgw_rw;

-- 网关只追加计量，不读、不改、不删分区表。INSERT 仍受 tenant_isolation 策略约束。
GRANT INSERT ON obs.llm_usage TO llmgw_rw;

-- 审计：只给追加函数的执行权限，不给 audit 下任何表或序列的权限。
GRANT USAGE ON SCHEMA audit TO llmgw_rw;
GRANT EXECUTE ON FUNCTION audit.append_audit_log(
    bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
) TO llmgw_rw;
REVOKE ALL ON ALL TABLES IN SCHEMA audit FROM llmgw_rw;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA audit FROM llmgw_rw;

-- ---------------------------------------------------------------------------
-- 4. 交接函数：由 obs_owner 所有的 SECURITY DEFINER，固定 search_path，表名和索引名写死
-- ---------------------------------------------------------------------------
-- 后端先建好分区表时，网关 V1 的 CREATE TABLE obs.llm_usage 会因表已存在而失败。
-- 交接做法：把分区表和会撞名的索引改名为 hold，让 V1 建出空的未分区表，删掉它，再把 hold 改回原名。
-- 分区表归 obs_owner，llmgw_rw 不是属主，改名交给下面两个函数。llmgw_rw 不获得属主权限。
--
-- 网关用 llmgw_rw 删除那张空表之前，必须同时确认三件事，少任何一条都不删，也不调用恢复函数：
--   1. obs.llm_usage_hold 存在；
--   2. 当前的 obs.llm_usage 是未分区表；
--   3. 当前的 obs.llm_usage 是空表。

CREATE OR REPLACE FUNCTION obs.park_llm_usage_for_gateway()
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, obs
AS $body$
DECLARE
    v_kind "char";
    v_pair text[];
BEGIN
    IF to_regclass('obs.llm_usage_hold') IS NOT NULL THEN
        RAISE EXCEPTION 'obs.llm_usage_hold 已存在，拒绝再次让开 obs.llm_usage'
            USING ERRCODE = '55000';
    END IF;

    SELECT c.relkind INTO v_kind
    FROM pg_class c
    WHERE c.oid = to_regclass('obs.llm_usage');

    IF v_kind IS DISTINCT FROM 'p' THEN
        RAISE EXCEPTION 'obs.llm_usage 不是分区表，拒绝让开'
            USING ERRCODE = '55000';
    END IF;

    ALTER TABLE obs.llm_usage RENAME TO llm_usage_hold;

    FOREACH v_pair SLICE 1 IN ARRAY ARRAY[
        ['idx_lu_trace', 'idx_lu_trace_hold'],
        ['idx_lu_cfg', 'idx_lu_cfg_hold'],
        ['llm_usage_pkey', 'llm_usage_pkey_hold']
    ]
    LOOP
        IF to_regclass(format('obs.%I', v_pair[1])) IS NOT NULL THEN
            EXECUTE format('ALTER INDEX obs.%I RENAME TO %I', v_pair[1], v_pair[2]);
        END IF;
    END LOOP;
END;
$body$;

CREATE OR REPLACE FUNCTION obs.restore_llm_usage_hold()
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, obs
AS $body$
DECLARE
    v_enabled boolean;
    v_forced boolean;
    v_owner text;
    v_pair text[];
BEGIN
    IF to_regclass('obs.llm_usage_hold') IS NULL THEN
        RAISE EXCEPTION '要恢复的 obs.llm_usage_hold 不存在，拒绝恢复'
            USING ERRCODE = '55000';
    END IF;

    -- 调用方必须先删掉 V1 建出的空表。obs.llm_usage 还在时不删、不改名。
    IF to_regclass('obs.llm_usage') IS NOT NULL THEN
        RAISE EXCEPTION 'obs.llm_usage 仍然存在，拒绝恢复 obs.llm_usage_hold'
            USING ERRCODE = '55000';
    END IF;

    FOREACH v_pair SLICE 1 IN ARRAY ARRAY[
        ['idx_lu_trace_hold', 'idx_lu_trace'],
        ['idx_lu_cfg_hold', 'idx_lu_cfg'],
        ['llm_usage_pkey_hold', 'llm_usage_pkey']
    ]
    LOOP
        IF to_regclass(format('obs.%I', v_pair[1])) IS NOT NULL THEN
            EXECUTE format('ALTER INDEX obs.%I RENAME TO %I', v_pair[1], v_pair[2]);
        END IF;
    END LOOP;

    ALTER TABLE obs.llm_usage_hold RENAME TO llm_usage;

    SELECT c.relrowsecurity, c.relforcerowsecurity, pg_get_userbyid(c.relowner)
      INTO v_enabled, v_forced, v_owner
    FROM pg_class c
    WHERE c.oid = 'obs.llm_usage'::regclass
      AND c.relkind = 'p';

    IF NOT FOUND THEN
        RAISE EXCEPTION '恢复后的 obs.llm_usage 不是分区表'
            USING ERRCODE = '55000';
    END IF;
    IF NOT v_enabled OR NOT v_forced THEN
        RAISE EXCEPTION '恢复后的 obs.llm_usage 必须 ENABLE 并且 FORCE ROW LEVEL SECURITY'
            USING ERRCODE = '55000';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_policy
        WHERE polrelid = 'obs.llm_usage'::regclass
          AND polname = 'tenant_isolation'
    ) THEN
        RAISE EXCEPTION '恢复后的 obs.llm_usage 缺少 tenant_isolation 策略'
            USING ERRCODE = '55000';
    END IF;
    IF v_owner IS DISTINCT FROM 'obs_owner' THEN
        RAISE EXCEPTION '恢复后的 obs.llm_usage 属主必须是 obs_owner，当前是 %', v_owner
            USING ERRCODE = '55000';
    END IF;
END;
$body$;

ALTER FUNCTION obs.park_llm_usage_for_gateway() OWNER TO obs_owner;
ALTER FUNCTION obs.restore_llm_usage_hold() OWNER TO obs_owner;

REVOKE ALL ON FUNCTION obs.park_llm_usage_for_gateway() FROM PUBLIC;
REVOKE ALL ON FUNCTION obs.restore_llm_usage_hold() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION obs.park_llm_usage_for_gateway() TO llmgw_rw;
GRANT EXECUTE ON FUNCTION obs.restore_llm_usage_hold() TO llmgw_rw;

-- ---------------------------------------------------------------------------
-- 5. ai_rw 写 obs 链路表
-- ---------------------------------------------------------------------------
-- PR #8 的助手以 ai_rw 连接，写入 obs.ai_trace、obs.llm_usage、obs.ai_span，
-- 并在结束时回写 obs.ai_trace 的 outcome。#8 的测试迁移 V900 给了这些权限，
-- 但 V204、V205、V206 只授给了 tpm_app 和 obs_etl，真实库上助手会因权限不足失败。
-- 按助手实际用到的给：不给 DELETE，不给 obs 里其他表，租户隔离策略不变。

GRANT USAGE ON SCHEMA obs TO ai_rw;
GRANT SELECT, INSERT, UPDATE ON obs.ai_trace TO ai_rw;
GRANT SELECT, INSERT ON obs.ai_span, obs.llm_usage TO ai_rw;

-- 与 V204 一致，已有的月分区也显式授权。直接访问分区时权限按分区本身检查。
DO $body$
DECLARE
    child regclass;
BEGIN
    FOR child IN
        SELECT inhrelid::regclass FROM pg_inherits WHERE inhparent = 'obs.ai_trace'::regclass
    LOOP
        EXECUTE format('GRANT SELECT, INSERT, UPDATE ON %s TO ai_rw', child);
    END LOOP;
    FOR child IN
        SELECT inhrelid::regclass FROM pg_inherits
        WHERE inhparent IN ('obs.ai_span'::regclass, 'obs.llm_usage'::regclass)
    LOOP
        EXECUTE format('GRANT SELECT, INSERT ON %s TO ai_rw', child);
    END LOOP;
END
$body$;
