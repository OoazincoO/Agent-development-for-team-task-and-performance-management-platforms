-- AI 协作写入：子任务来源 AI_SPLIT，并记录 ai_trace_id。
-- 不修改任何已合入迁移（V1、V200–V208）。幂等仍走现有 Redis Idempotency-Key。

ALTER TABLE biz.task DROP CONSTRAINT task_source_chk;
ALTER TABLE biz.task ADD CONSTRAINT task_source_chk CHECK (source IN ('MANUAL', 'AI_DRAFT', 'AI_SPLIT'));

ALTER TABLE biz.task ADD COLUMN ai_trace_id TEXT;
COMMENT ON COLUMN biz.task.ai_trace_id IS '确认 AI 草稿时写入的 trace；人工创建为空。';
