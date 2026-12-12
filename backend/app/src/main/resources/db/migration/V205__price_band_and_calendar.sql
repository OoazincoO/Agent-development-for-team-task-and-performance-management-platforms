-- 峰谷价规则、全国工作日历、价目和配额。
-- 原草稿 V103__price_band_and_calendar.sql，版本改为 V205。
-- 全国日历和价目是平台级数据，设计文档明确不带 tenant_id，这里不开租户 RLS。
-- 不插入价格，也不插入时段。价格由超管按当时的官方价格页录入。
-- 依据：效能度量设计 §2.3、§2.4；AI 工程设计 Q6。

CREATE TABLE obs.model_price (
    price_id            BIGINT        PRIMARY KEY,
    price_kind          VARCHAR(12)   NOT NULL DEFAULT 'DEEPSEEK',
    model               VARCHAR(64)   NOT NULL,
    price_band          VARCHAR(8)    NOT NULL DEFAULT 'FLAT',
    input_cache_hit_per_mtok  NUMERIC(12,6) NOT NULL DEFAULT 0,
    input_cache_miss_per_mtok NUMERIC(12,6) NOT NULL DEFAULT 0,
    output_per_mtok     NUMERIC(12,6) NOT NULL DEFAULT 0,
    per_call_cny        NUMERIC(12,6) NOT NULL DEFAULT 0,
    currency            CHAR(3)       NOT NULL DEFAULT 'CNY',
    source_note         VARCHAR(200),
    effective_from      timestamptz   NOT NULL,
    effective_to        timestamptz,
    created_by          BIGINT        NOT NULL,
    created_at          timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT uq_model_price UNIQUE (model, price_band, effective_from),
    CONSTRAINT chk_model_price_kind CHECK (price_kind IN ('DEEPSEEK', 'INTERNAL')),
    CONSTRAINT chk_model_price_band CHECK (price_band IN ('PEAK', 'OFF_PEAK', 'FLAT')),
    CONSTRAINT chk_model_price_nonneg CHECK (
        input_cache_hit_per_mtok >= 0
        AND input_cache_miss_per_mtok >= 0
        AND output_per_mtok >= 0
        AND per_call_cny >= 0
    ),
    CONSTRAINT chk_model_price_window CHECK (effective_to IS NULL OR effective_to > effective_from)
);

COMMENT ON TABLE obs.model_price IS
    '模型价目，按调用发生时的生效行计费，调价不改历史。本迁移不写入具体价格。';
COMMENT ON COLUMN obs.model_price.model IS '实际模型名或 Embedding 部署名，来自模型设置。不在迁移里写死。';
COMMENT ON COLUMN obs.model_price.price_band IS 'PEAK、OFF_PEAK 或 FLAT。FLAT 用于不分时段的内部折算。';
COMMENT ON COLUMN obs.model_price.input_cache_hit_per_mtok IS '输入缓存命中，元 / 百万 token。';
COMMENT ON COLUMN obs.model_price.input_cache_miss_per_mtok IS '输入缓存未命中，元 / 百万 token。';
COMMENT ON COLUMN obs.model_price.output_per_mtok IS '输出，元 / 百万 token，含推理 token。';
COMMENT ON COLUMN obs.model_price.source_note IS '价格来源和核对日期，短句。不放 Key。';

-- 峰谷时段。时区固定 Asia/Shanghai。匹配不到时业务侧按 PEAK 计价。
CREATE TABLE obs.price_band_rule (
    rule_id             BIGINT        PRIMARY KEY,
    price_kind          VARCHAR(12)   NOT NULL DEFAULT 'DEEPSEEK',
    day_type            VARCHAR(8)    NOT NULL,
    start_local         TIME          NOT NULL,
    end_local           TIME          NOT NULL,
    price_band          VARCHAR(8)    NOT NULL,
    effective_from      timestamptz   NOT NULL,
    effective_to        timestamptz,
    source_note         VARCHAR(200),
    created_by          BIGINT        NOT NULL,
    CONSTRAINT chk_price_band_kind CHECK (price_kind IN ('DEEPSEEK', 'INTERNAL')),
    CONSTRAINT chk_price_band_day CHECK (day_type IN ('WORKDAY', 'OFFDAY')),
    CONSTRAINT chk_price_band_band CHECK (price_band IN ('PEAK', 'OFF_PEAK')),
    CONSTRAINT chk_price_band_window CHECK (effective_to IS NULL OR effective_to > effective_from)
);

COMMENT ON TABLE obs.price_band_rule IS
    '峰谷时段规则。用请求开始时间换到 Asia/Shanghai，再按全国工作日历判定 WORKDAY 或 OFFDAY。本迁移不预置时段。';
COMMENT ON COLUMN obs.price_band_rule.day_type IS 'WORKDAY 或 OFFDAY，由 obs.cn_workday_calendar.is_workday 决定。';
COMMENT ON COLUMN obs.price_band_rule.start_local IS '本地时间，含起始，不含结束。';
COMMENT ON COLUMN obs.price_band_rule.end_local IS '本地时间，不含该时刻。';
COMMENT ON COLUMN obs.price_band_rule.source_note IS '以官方价格页为准，录入时写核对日期。';

-- 平台级法定日历。没有 tenant_id。租户日历可以从这里复制，复制后的本公司调整不回写这张表。
CREATE TABLE obs.cn_workday_calendar (
    cal_date        date          PRIMARY KEY,
    is_workday      BOOLEAN       NOT NULL,
    note            VARCHAR(64),
    source_note     VARCHAR(200),
    updated_by      BIGINT        NOT NULL,
    updated_at      timestamptz   NOT NULL DEFAULT now()
);

COMMENT ON TABLE obs.cn_workday_calendar IS
    '全国工作日历，平台级，无 tenant_id，不开租户 RLS。法定节假日 is_workday 为 false，调休补班为 true。第 1 周由超管录入，本迁移不预置日期。';
COMMENT ON COLUMN obs.cn_workday_calendar.is_workday IS 'true 表示工作日或调休补班，false 表示周末或法定节假日。';
COMMENT ON COLUMN obs.cn_workday_calendar.source_note IS '来源说明，例如国务院办公厅放假通知及年份。';
COMMENT ON COLUMN obs.cn_workday_calendar.updated_by IS '维护人用户 ID。平台管理员，不表示某个租户。';

-- 配额。租户级行的 dept_id 为空。
CREATE TABLE obs.llm_quota (
    tenant_id           BIGINT        NOT NULL,
    dept_id             BIGINT,
    period              VARCHAR(8)    NOT NULL,
    quota_tokens        BIGINT,
    cost_limit          NUMERIC(14,6),
    per_capita_daily_cost NUMERIC(8,2) NOT NULL DEFAULT 1.00,
    min_daily_cost      NUMERIC(8,2)  NOT NULL DEFAULT 50.00,
    scheduled_reserve_ratio NUMERIC(3,2) NOT NULL DEFAULT 0.20,
    soft_threshold      NUMERIC(3,2)  NOT NULL DEFAULT 0.80,
    degrade_threshold   NUMERIC(3,2)  NOT NULL DEFAULT 0.90,
    hard_threshold      NUMERIC(3,2)  NOT NULL DEFAULT 1.00,
    updated_by          BIGINT,
    updated_at          timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT uq_llm_quota UNIQUE NULLS NOT DISTINCT (tenant_id, dept_id, period),
    CONSTRAINT chk_llm_quota_period CHECK (period IN ('DAY', 'MONTH')),
    CONSTRAINT chk_llm_quota_nonneg CHECK (
        (quota_tokens IS NULL OR quota_tokens >= 0)
        AND (cost_limit IS NULL OR cost_limit >= 0)
        AND per_capita_daily_cost >= 0
        AND min_daily_cost >= 0
        AND scheduled_reserve_ratio >= 0
        AND scheduled_reserve_ratio <= 1
    ),
    CONSTRAINT chk_llm_quota_threshold CHECK (
        soft_threshold > 0
        AND soft_threshold < degrade_threshold
        AND degrade_threshold < hard_threshold
        AND hard_threshold <= 1
    )
);

COMMENT ON TABLE obs.llm_quota IS
    '租户或部门配额。dept_id 为空表示租户级。日预算默认按人头：max(在岗人数 × 每人每天金额, 下限)，其中定时池预留比例默认 0.20。';
COMMENT ON COLUMN obs.llm_quota.per_capita_daily_cost IS '每人每天金额，设计初值 1.00 元。';
COMMENT ON COLUMN obs.llm_quota.min_daily_cost IS '日预算下限，设计初值 50.00 元。';
COMMENT ON COLUMN obs.llm_quota.scheduled_reserve_ratio IS '定时池预留比例，设计初值 0.20。手动调用不占用定时池。';
COMMENT ON COLUMN obs.llm_quota.soft_threshold IS '告警阈值，设计初值 0.80。';
COMMENT ON COLUMN obs.llm_quota.degrade_threshold IS '部分降级阈值，设计初值 0.90。';
COMMENT ON COLUMN obs.llm_quota.hard_threshold IS '退回规则模板的阈值，设计初值 1.00。';

SELECT obs.apply_tenant_rls('obs.llm_quota');

-- 价目和全国日历没有 tenant_id，不做租户策略。写入仍应只来自平台管理员的后台操作。
GRANT SELECT, INSERT, UPDATE ON
    obs.model_price,
    obs.price_band_rule,
    obs.cn_workday_calendar
TO tpm_app;

GRANT SELECT ON obs.model_price, obs.price_band_rule, obs.cn_workday_calendar TO obs_etl;
GRANT SELECT, INSERT, UPDATE ON obs.llm_quota TO tpm_app, obs_etl;

-- 表的属主交给 obs_owner，并强制 RLS 对属主也生效。
-- 超级用户仍然绕过 RLS，应用连接不要用超级用户。
DO $$
DECLARE
    rel regclass;
BEGIN
    FOR rel IN
        SELECT c.oid::regclass
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'obs'
          AND c.relkind IN ('r', 'p')
    LOOP
        EXECUTE format('ALTER TABLE %s OWNER TO obs_owner', rel);
    END LOOP;
END $$;

ALTER VIEW obs.v_llm_real_model_call OWNER TO obs_owner;
ALTER FUNCTION obs.apply_tenant_rls(regclass) OWNER TO obs_owner;
ALTER FUNCTION obs.apply_tenant_rls_tree(regclass) OWNER TO obs_owner;
ALTER FUNCTION obs.online_eval_payload_ok(text, jsonb, text[]) OWNER TO obs_owner;
