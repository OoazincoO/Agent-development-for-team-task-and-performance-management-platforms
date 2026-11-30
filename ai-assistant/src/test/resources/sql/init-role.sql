DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_rw') THEN
    CREATE ROLE ai_rw LOGIN PASSWORD 'local-demo-only' NOBYPASSRLS;
  END IF;
END
$$;
GRANT CONNECT ON DATABASE teamtask TO ai_rw;
GRANT TEMP ON DATABASE teamtask TO ai_rw;
