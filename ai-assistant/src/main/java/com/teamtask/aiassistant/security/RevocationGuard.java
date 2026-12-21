package com.teamtask.aiassistant.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.audit.AuditEvent;
import com.teamtask.aiassistant.audit.AuditSink;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.support.Ids;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
public class RevocationGuard {

    private final RevokedJtiStore revoked;
    private final AuditSink audit;
    private final ObjectMapper mapper;

    public RevocationGuard(RevokedJtiStore revoked, AuditSink audit, ObjectMapper mapper) {
        this.revoked = revoked;
        this.audit = audit;
        this.mapper = mapper;
    }

    public void enforce(UserPrincipal user, String requestId) {
        if (user.jti() == null || user.jti().isBlank()) {
            reject(user, requestId, "MISSING_JTI");
        }
        try {
            if (revoked.isRevoked(user.jti())) {
                reject(user, requestId, "REVOKED_JTI");
            }
        } catch (AiException ex) {
            throw ex;
        } catch (DataAccessException ex) {
            reject(user, requestId, "REVOCATION_STORE_UNAVAILABLE");
        }
    }

    private void reject(UserPrincipal user, String requestId, String reason) {
        ObjectNode detail = mapper.createObjectNode();
        detail.put("reason", reason);
        detail.put("scope_ver", user.scopeVer());
        audit.append(new AuditEvent(
                user.tenantId(),
                Ids.snowflake(),
                "ai.auth.rejected",
                "DENIED",
                user.userId(),
                Long.toString(user.userId()),
                requestId,
                requestId,
                user.userId(),
                user.dataScope(),
                detail.toString()));
        throw new AiException(AiErrorCode.TOKEN_REVOKED, "登录已失效");
    }
}
