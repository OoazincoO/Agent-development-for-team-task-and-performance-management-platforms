package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.crypto.EncryptedSecret;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class InMemoryModelCredentialRepository implements ModelCredentialRepository {

    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, ModelCredential> rows = new ConcurrentHashMap<>();

    @Override
    public synchronized ModelCredential upsertActive(Long tenantId, String baseUrl, EncryptedSecret secret, long updatedBy) {
        Optional<ModelCredential> existing = tenantId == null ? findPlatformDefault() : findActive(tenantId);
        Instant now = Instant.now();
        if (existing.isPresent()) {
            ModelCredential row = copy(existing.get(), baseUrl, secret, "ACTIVE", now, updatedBy, now);
            rows.put(row.id(), row);
            return row;
        }
        long id = ids.incrementAndGet();
        ModelCredential created = new ModelCredential(
                id, tenantId, baseUrl, secret.keyCiphertext(), secret.keyIv(), secret.dekCiphertext(),
                secret.masterKeyId(), secret.keyLast4(), "ACTIVE", now, updatedBy, now);
        rows.put(id, created);
        return created;
    }

    @Override
    public Optional<ModelCredential> findActive(long tenantId) {
        return rows.values().stream()
                .filter(row -> row.tenantId() != null && row.tenantId() == tenantId && "ACTIVE".equals(row.status()))
                .findFirst();
    }

    @Override
    public Optional<ModelCredential> findPlatformDefault() {
        return rows.values().stream()
                .filter(row -> row.tenantId() == null && "ACTIVE".equals(row.status()))
                .findFirst();
    }

    @Override
    public synchronized void markStatus(long id, String status) {
        ModelCredential row = rows.get(id);
        if (row == null) {
            return;
        }
        rows.put(id, copy(row, row.baseUrl(), secretOf(row), status, row.verifiedAt(), row.updatedBy(), Instant.now()));
    }

    @Override
    public synchronized void revoke(long id) {
        ModelCredential row = rows.get(id);
        if (row == null) {
            return;
        }
        rows.put(id, new ModelCredential(
                row.id(), row.tenantId(), row.baseUrl(), null, null, null,
                row.masterKeyId(), null, "REVOKED", row.verifiedAt(), row.updatedBy(), Instant.now()));
    }

    public synchronized void clear() {
        rows.clear();
        ids.set(0);
    }

    private static EncryptedSecret secretOf(ModelCredential row) {
        return new EncryptedSecret(row.keyCiphertext(), row.keyIv(), row.dekCiphertext(), row.masterKeyId(), row.keyLast4());
    }

    private static ModelCredential copy(ModelCredential row, String baseUrl, EncryptedSecret secret, String status,
                                        Instant verifiedAt, long updatedBy, Instant updatedAt) {
        return new ModelCredential(
                row.id(), row.tenantId(), baseUrl, secret.keyCiphertext(), secret.keyIv(), secret.dekCiphertext(),
                secret.masterKeyId(), secret.keyLast4(), status, verifiedAt, updatedBy, updatedAt);
    }
}
