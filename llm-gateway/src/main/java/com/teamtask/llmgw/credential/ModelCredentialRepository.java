package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.crypto.EncryptedSecret;

import java.util.Optional;

public interface ModelCredentialRepository {

    ModelCredential upsertActive(Long tenantId, String baseUrl, EncryptedSecret secret, long updatedBy);

    Optional<ModelCredential> findActive(long tenantId);

    Optional<ModelCredential> findPlatformDefault();

    void markStatus(long id, String status);

    void revoke(long id);

    default Optional<ModelCredential> resolve(long tenantId) {
        Optional<ModelCredential> own = findActive(tenantId);
        if (own.isPresent()) {
            return own;
        }
        return findPlatformDefault();
    }
}
