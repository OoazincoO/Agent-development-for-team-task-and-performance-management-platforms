-- 本地演示：在应用启动前创建 AI 服务使用的数据库角色。
-- 口令与 .env.example 的占位值一致，不是生产凭据。
-- 正式环境由部署流程创建角色，不要复用这个口令。
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_rw') THEN
    CREATE ROLE ai_rw LOGIN PASSWORD 'local-demo-only' NOBYPASSRLS;
  END IF;
END
$$;
GRANT CONNECT ON DATABASE teamtask TO ai_rw;
GRANT TEMP ON DATABASE teamtask TO ai_rw;
