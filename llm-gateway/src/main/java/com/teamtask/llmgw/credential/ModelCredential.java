package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.crypto.EnvelopeCipher;

import java.time.Instant;

public final class ModelCredential {

    private final long id;
    private final Long tenantId;
    private final String baseUrl;
    private final byte[] keyCiphertext;
    private final byte[] keyIv;
    private final byte[] dekCiphertext;
    private final String masterKeyId;
    private final String keyLast4;
    private final String status;
    private final Instant verifiedAt;
    private final long updatedBy;
    private final Instant updatedAt;

    public ModelCredential(long id, Long tenantId, String baseUrl, byte[] keyCiphertext, byte[] keyIv,
                           byte[] dekCiphertext, String masterKeyId, String keyLast4, String status,
                           Instant verifiedAt, long updatedBy, Instant updatedAt) {
        this.id = id;
        this.tenantId = tenantId;
        this.baseUrl = baseUrl;
        this.keyCiphertext = keyCiphertext;
        this.keyIv = keyIv;
        this.dekCiphertext = dekCiphertext;
        this.masterKeyId = masterKeyId;
        this.keyLast4 = keyLast4 == null ? null : keyLast4.trim();
        this.status = status;
        this.verifiedAt = verifiedAt;
        this.updatedBy = updatedBy;
        this.updatedAt = updatedAt;
    }

    public long id() {
        return id;
    }

    public Long tenantId() {
        return tenantId;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public byte[] keyCiphertext() {
        return keyCiphertext;
    }

    public byte[] keyIv() {
        return keyIv;
    }

    public byte[] dekCiphertext() {
        return dekCiphertext;
    }

    public String masterKeyId() {
        return masterKeyId;
    }

    public String keyLast4() {
        return keyLast4;
    }

    public String status() {
        return status;
    }

    public Instant verifiedAt() {
        return verifiedAt;
    }

    public long updatedBy() {
        return updatedBy;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public boolean platformDefault() {
        return tenantId == null;
    }

    public String mask() {
        return keyLast4 == null ? null : EnvelopeCipher.mask(keyLast4);
    }

    @Override
    public String toString() {
        return "ModelCredential{id=" + id + ", tenantId=" + tenantId + ", status=" + status + ", keyMask=" + mask() + "}";
    }
}
