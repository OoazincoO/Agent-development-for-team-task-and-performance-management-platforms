package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.crypto.EncryptedSecret;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Optional;

public final class JdbcModelCredentialRepository implements ModelCredentialRepository {

    private static final RowMapper<ModelCredential> MAPPER = (rs, rowNum) -> new ModelCredential(
            rs.getLong("id"),
            (Long) rs.getObject("tenant_id"),
            rs.getString("base_url"),
            rs.getBytes("key_ciphertext"),
            rs.getBytes("key_iv"),
            rs.getBytes("dek_ciphertext"),
            rs.getString("master_key_id"),
            rs.getString("key_last4"),
            rs.getString("status"),
            rs.getTimestamp("verified_at").toInstant(),
            rs.getLong("updated_by"),
            rs.getTimestamp("updated_at").toInstant());

    private final JdbcTemplate jdbc;

    public JdbcModelCredentialRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public ModelCredential upsertActive(Long tenantId, String baseUrl, EncryptedSecret secret, long updatedBy) {
        Optional<ModelCredential> existing = tenantId == null ? findPlatformDefault() : findActive(tenantId);
        Instant now = Instant.now();
        if (existing.isPresent()) {
            jdbc.update("""
                            UPDATE llmgw.model_credential
                            SET base_url = ?, key_ciphertext = ?, key_iv = ?, dek_ciphertext = ?,
                                master_key_id = ?, key_last4 = ?, status = 'ACTIVE', verified_at = ?, updated_by = ?, updated_at = ?
                            WHERE id = ?
                            """,
                    baseUrl, secret.keyCiphertext(), secret.keyIv(), secret.dekCiphertext(), secret.masterKeyId(),
                    secret.keyLast4(), Timestamp.from(now), updatedBy, Timestamp.from(now), existing.get().id());
            return findById(existing.get().id()).orElseThrow();
        }
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO llmgw.model_credential
                    (tenant_id, base_url, key_ciphertext, key_iv, dek_ciphertext, master_key_id, key_last4, status, verified_at, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            if (tenantId == null) {
                ps.setNull(1, Types.BIGINT);
            } else {
                ps.setLong(1, tenantId);
            }
            ps.setString(2, baseUrl);
            ps.setBytes(3, secret.keyCiphertext());
            ps.setBytes(4, secret.keyIv());
            ps.setBytes(5, secret.dekCiphertext());
            ps.setString(6, secret.masterKeyId());
            ps.setString(7, secret.keyLast4());
            ps.setTimestamp(8, Timestamp.from(now));
            ps.setLong(9, updatedBy);
            return ps;
        }, keys);
        Number id = keys.getKey();
        if (id == null) {
            throw new IllegalStateException("credential id was not generated");
        }
        return findById(id.longValue()).orElseThrow();
    }

    @Override
    public Optional<ModelCredential> findActive(long tenantId) {
        return jdbc.query("SELECT * FROM llmgw.model_credential WHERE tenant_id = ? AND status = 'ACTIVE'", MAPPER, tenantId)
                .stream().findFirst();
    }

    @Override
    public Optional<ModelCredential> findPlatformDefault() {
        return jdbc.query("SELECT * FROM llmgw.model_credential WHERE tenant_id IS NULL AND status = 'ACTIVE'", MAPPER)
                .stream().findFirst();
    }

    @Override
    public void markStatus(long id, String status) {
        jdbc.update("UPDATE llmgw.model_credential SET status = ?, updated_at = now() WHERE id = ?", status, id);
    }

    @Override
    public void revoke(long id) {
        jdbc.update("""
                UPDATE llmgw.model_credential
                SET status = 'REVOKED', key_ciphertext = NULL, key_iv = NULL, dek_ciphertext = NULL, key_last4 = NULL, updated_at = now()
                WHERE id = ?
                """, id);
    }

    private Optional<ModelCredential> findById(long id) {
        return jdbc.query("SELECT * FROM llmgw.model_credential WHERE id = ?", MAPPER, id).stream().findFirst();
    }
}
