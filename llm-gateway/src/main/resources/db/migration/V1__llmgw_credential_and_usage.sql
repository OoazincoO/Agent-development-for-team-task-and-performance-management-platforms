-- LLM 网关独占 schema。AI 助手与业务服务的数据库角色不应获得 llmgw 的权限（角色落地后另行 GRANT）。
-- 主密钥不在本脚本里。dek_ciphertext 的布局是 12 字节 GCM IV || AES-256-GCM(DEK)；
-- 设计 DDL 没有单独的 dek_iv 列，IV 因此放在密文前面。key_iv 只用于 API Key 本体。

CREATE SCHEMA IF NOT EXISTS llmgw;
CREATE SCHEMA IF NOT EXISTS obs;

CREATE TABLE llmgw.model_credential (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT NULL,
    base_url         TEXT        NOT NULL,
    key_ciphertext   BYTEA,
    key_iv           BYTEA,
    dek_ciphertext   BYTEA,
    master_key_id    VARCHAR(32) NOT NULL,
    key_last4        CHAR(4),
    status           VARCHAR(16) NOT NULL,
    verified_at      TIMESTAMPTZ,
    updated_by       BIGINT NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- tenant_id 0 保留给“平台默认”这一行的唯一索引，不能分配给真实租户。
CREATE UNIQUE INDEX uq_model_credential_tenant
    ON llmgw.model_credential (COALESCE(tenant_id, 0))
    WHERE status <> 'REVOKED';

CREATE TABLE llmgw.model_setting (
    version          INT PRIMARY KEY,
    content          JSONB NOT NULL,
    smoke_eval_run   BIGINT,
    created_by       BIGINT NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    active           BOOLEAN NOT NULL DEFAULT false
);

CREATE UNIQUE INDEX uq_model_setting_active
    ON llmgw.model_setting (active)
    WHERE active;

-- 最小计量表。可观测设计中的按月分区、价格表、配额表本版不做。
-- 不设 mode 列。真实模型成功率按 degrade_reason 为空且 status = OK 统计。
-- 不存 Key 明文、指纹或末四位；只存 credential_id。
CREATE TABLE obs.llm_usage (
    gateway_request_id   CHAR(26)      NOT NULL,
    tenant_id            BIGINT        NOT NULL,
    dept_id              BIGINT,
    user_id              BIGINT,
    trace_id             VARCHAR(32),
    feature              VARCHAR(24)   NOT NULL,
    prompt_id            VARCHAR(64),
    prompt_version       VARCHAR(32),
    model_requested      VARCHAR(64)   NOT NULL,
    model_final          VARCHAR(64),
    logical_model        VARCHAR(16)   NOT NULL,
    actual_model         VARCHAR(64),
    thinking_mode        VARCHAR(10),
    model_config_version INT           NOT NULL,
    credential_id        BIGINT,
    credential_is_platform_default BOOLEAN,
    call_mode            VARCHAR(8)    NOT NULL,
    is_replay            BOOLEAN       GENERATED ALWAYS AS (call_mode = 'REPLAY') STORED,
    upstream_status      SMALLINT,
    price_band           VARCHAR(8),
    trigger_type         VARCHAR(12)   NOT NULL DEFAULT 'USER',
    user_action          VARCHAR(16),
    quota_pool           VARCHAR(10)   NOT NULL DEFAULT 'MANUAL',
    attempt_count        SMALLINT      NOT NULL DEFAULT 1,
    input_tokens         INT           NOT NULL DEFAULT 0,
    prompt_cache_hit_tokens  INT       NOT NULL DEFAULT 0,
    prompt_cache_miss_tokens INT       NOT NULL DEFAULT 0,
    output_tokens        INT           NOT NULL DEFAULT 0,
    reasoning_tokens     INT,
    reasoning_content_returned BOOLEAN NOT NULL DEFAULT false,
    repair_retries       SMALLINT      NOT NULL DEFAULT 0 CHECK (repair_retries <= 1),
    repair_kind          VARCHAR(12),
    schema_valid         BOOLEAN,
    stream_repairing     BOOLEAN       NOT NULL DEFAULT false,
    cost_guard_triggered BOOLEAN       NOT NULL DEFAULT false,
    token_estimated      BOOLEAN       NOT NULL DEFAULT false,
    cacheable            BOOLEAN       NOT NULL DEFAULT true,
    cache_hit            BOOLEAN       NOT NULL DEFAULT false,
    degraded             BOOLEAN       NOT NULL DEFAULT false,
    degrade_reason       VARCHAR(32),
    cost                 NUMERIC(14,6) NOT NULL DEFAULT 0,
    duration_ms          INT           NOT NULL,
    status               VARCHAR(12)   NOT NULL,
    error_code           VARCHAR(32),
    input_hash           CHAR(64),
    started_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, gateway_request_id, started_at)
);

CREATE INDEX idx_lu_trace ON obs.llm_usage (trace_id);
CREATE INDEX idx_lu_cfg ON obs.llm_usage (tenant_id, model_config_version, started_at);
