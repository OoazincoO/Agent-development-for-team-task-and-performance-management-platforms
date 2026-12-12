package com.teamtask.llmgw.config;

import org.springframework.jdbc.core.JdbcTemplate;

public final class JdbcConfigVersionStore implements ConfigVersionStore {

    private final JdbcTemplate jdbc;

    public JdbcConfigVersionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public int initialize(String contentJson) {
        Integer current = jdbc.query(
                "SELECT version FROM llmgw.model_setting WHERE active ORDER BY version DESC LIMIT 1",
                rs -> rs.next() ? rs.getInt(1) : null);
        if (current != null) {
            return current;
        }
        jdbc.update(
                "INSERT INTO llmgw.model_setting (version, content, created_by, active) VALUES (1, CAST(? AS jsonb), 0, true)",
                contentJson);
        return 1;
    }

    @Override
    public synchronized int bump(String contentJson, long updatedBy) {
        Integer current = jdbc.queryForObject("SELECT COALESCE(MAX(version), 0) FROM llmgw.model_setting", Integer.class);
        int next = current == null ? 1 : current + 1;
        jdbc.update("UPDATE llmgw.model_setting SET active = false WHERE active");
        jdbc.update(
                "INSERT INTO llmgw.model_setting (version, content, created_by, active) VALUES (?, CAST(? AS jsonb), ?, true)",
                next, contentJson, updatedBy);
        return next;
    }

    @Override
    public synchronized void reset(int version, String contentJson) {
        jdbc.update("DELETE FROM llmgw.model_setting");
        jdbc.update(
                "INSERT INTO llmgw.model_setting (version, content, created_by, active) VALUES (?, CAST(? AS jsonb), 0, true)",
                version, contentJson);
    }
}
