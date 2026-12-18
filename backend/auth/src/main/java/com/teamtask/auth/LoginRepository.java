package com.teamtask.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class LoginRepository {

    private final JdbcTemplate jdbc;

    public LoginRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Long> findTenantId(String tenantCode) {
        List<Long> ids = jdbc.query(
                "SELECT biz.lookup_tenant_id(?)",
                (rs, rowNum) -> (Long) rs.getObject(1),
                tenantCode);
        if (ids.isEmpty() || ids.getFirst() == null) {
            return Optional.empty();
        }
        return Optional.of(ids.getFirst());
    }

    public Optional<LoginMatch> resolve(String tenantCode, byte[] emailHmac) {
        List<LoginMatch> rows = jdbc.query(
                "SELECT * FROM biz.resolve_login(?, ?)",
                (rs, rowNum) -> new LoginMatch(
                        rs.getLong("tenant_id"),
                        rs.getLong("user_id"),
                        rs.getString("password_hash"),
                        rs.getInt("status"),
                        rs.getBoolean("totp_enabled"),
                        rs.getBytes("totp_secret_enc")),
                tenantCode, emailHmac);
        return rows.stream().findFirst();
    }
}
