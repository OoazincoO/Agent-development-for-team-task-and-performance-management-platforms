package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.config.BaseUrls;
import com.teamtask.llmgw.config.GatewayProperties;
import com.teamtask.llmgw.config.RuntimeSettings;
import com.teamtask.llmgw.crypto.EnvelopeCipher;
import com.teamtask.llmgw.crypto.EncryptedSecret;
import com.teamtask.llmgw.crypto.MasterKeys;
import com.teamtask.llmgw.web.GatewayException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Service
public class CredentialService {

    private final ModelCredentialRepository repository;
    private final EnvelopeCipher cipher;
    private final MasterKeys masterKeys;
    private final CredentialVerifier verifier;
    private final RuntimeSettings settings;
    private final GatewayProperties properties;
    private final UpstreamHealth upstreamHealth;
    private final ObjectProvider<PlatformTransactionManager> transactions;
    private final CredentialAuditSink audit;

    public CredentialService(ModelCredentialRepository repository, EnvelopeCipher cipher, MasterKeys masterKeys,
                             CredentialVerifier verifier, RuntimeSettings settings, GatewayProperties properties,
                             UpstreamHealth upstreamHealth, ObjectProvider<PlatformTransactionManager> transactions,
                             CredentialAuditSink audit) {
        this.repository = repository;
        this.cipher = cipher;
        this.masterKeys = masterKeys;
        this.verifier = verifier;
        this.settings = settings;
        this.properties = properties;
        this.upstreamHealth = upstreamHealth;
        this.transactions = transactions;
        this.audit = audit;
    }

    public Map<String, Object> save(Long tenantId, String baseUrl, String apiKey, long actorUserId, long actorTenantId) {
        CredentialWriteScope.requirePlatformDefault(tenantId, null);
        masterKeys.require();
        BaseUrls.requireAllowed(baseUrl, properties.getBaseUrlAllowlist());
        VerificationResult result = verifier.verify(apiKey, BaseUrls.normalize(baseUrl), settings.document().modelAllowlist());
        if (!result.ok()) {
            audit.append(new CredentialAuditEvent(
                    CredentialAuditEvent.VERIFY_FAILED, "FAILURE", actorUserId, actorTenantId,
                    EnvelopeCipher.last4(apiKey), null, null, null));
            throw new GatewayException(422, "CREDENTIAL_VERIFY_FAILED", "凭证校验失败，仍使用旧 Key",
                    null, Map.of("reason", result.reason()));
        }
        PlatformTransactionManager manager = transactions.getIfAvailable();
        if (manager == null) {
            return saveInStore(baseUrl, apiKey, actorUserId, actorTenantId);
        }
        return new TransactionTemplate(manager).execute(status -> saveInStore(baseUrl, apiKey, actorUserId, actorTenantId));
    }

    private Map<String, Object> saveInStore(String baseUrl, String apiKey, long actorUserId, long actorTenantId) {
        boolean replacing = repository.findPlatformDefault().isPresent();
        EncryptedSecret secret = cipher.encrypt(masterKeys.require(), masterKeys.id(), apiKey);
        ModelCredential stored = repository.upsertActive(null, BaseUrls.normalize(baseUrl), secret, actorUserId);
        upstreamHealth.clear();
        int version = settings.bump("credential", actorUserId);
        audit.append(new CredentialAuditEvent(
                replacing ? CredentialAuditEvent.REPLACED : CredentialAuditEvent.CREATED,
                "SUCCESS", actorUserId, actorTenantId, secret.keyLast4(), stored.id(), null, null));
        return view(stored, version);
    }

    public Map<String, Object> platformView() {
        return repository.findPlatformDefault()
                .map(row -> view(row, settings.version()))
                .orElseThrow(() -> new GatewayException(404, "CREDENTIAL_NOT_FOUND", "没有平台默认凭证"));
    }

    public Map<String, Object> revokePlatform(long actorUserId, long actorTenantId) {
        ModelCredential row = repository.findPlatformDefault()
                .orElseThrow(() -> new GatewayException(404, "CREDENTIAL_NOT_FOUND", "没有平台默认凭证"));
        // key_last4 为空时仍记审计。事件只接受 null 或恰好 4 个字符，不会把整把 Key 写进去。
        String last4 = row.keyLast4();
        repository.revoke(row.id());
        int version = settings.bump("revoke", actorUserId);
        upstreamHealth.block("KEY_REVOKED");
        audit.append(new CredentialAuditEvent(
                CredentialAuditEvent.REVOKED, "SUCCESS", actorUserId, actorTenantId, last4, row.id(), null, null));
        return Map.of(
                "credential_id", row.id(),
                "status", "REVOKED",
                "model_config_version", version);
    }

    /**
     * 仅供上游调用解密。禁止把返回值写入响应、日志或审计。
     */
    public Optional<ResolvedCredential> loadForCall(long tenantId) {
        return repository.resolve(tenantId)
                .filter(row -> row.keyCiphertext() != null && "ACTIVE".equals(row.status()))
                .map(row -> new ResolvedCredential(
                        row.id(),
                        row.platformDefault(),
                        row.baseUrl(),
                        cipher.decrypt(masterKeys.require(), row.masterKeyId(), row.keyCiphertext(), row.keyIv(), row.dekCiphertext())));
    }

    private static Map<String, Object> view(ModelCredential row, int version) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("credential_id", row.id());
        body.put("tenant_id", row.tenantId());
        body.put("base_url", row.baseUrl());
        body.put("key_mask", row.mask());
        body.put("status", row.status());
        body.put("platform_default", row.platformDefault());
        body.put("model_config_version", version);
        body.put("verified_at", row.verifiedAt() == null ? null : row.verifiedAt().toString());
        body.put("updated_by", row.updatedBy());
        return body;
    }
}
