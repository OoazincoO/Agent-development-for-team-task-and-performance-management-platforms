package com.teamtask.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.ActiveAccountLoader;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.tenant.TenantContext;
import io.jsonwebtoken.JwtException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class TokenExchangeService {

    static final String GRANT_TYPE = "urn:ietf:params:oauth:grant-type:token-exchange";
    static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";
    static final Duration READ_TTL = Duration.ofMinutes(5);
    static final Duration WRITE_TTL = Duration.ofSeconds(60);

    private static final Set<String> READ_SCOPES = Set.of("task:read", "report:read");
    private static final Set<String> WRITE_SCOPES = Set.of("task:write", "report:write");

    private final JwtService jwt;
    private final DelegationJwtService delegation;
    private final RefreshTokenService sessions;
    private final ActiveAccountLoader accounts;
    private final AuditSink audit;

    public TokenExchangeService(
            JwtService jwt,
            DelegationJwtService delegation,
            RefreshTokenService sessions,
            ActiveAccountLoader accounts,
            AuditSink audit) {
        this.jwt = jwt;
        this.delegation = delegation;
        this.sessions = sessions;
        this.accounts = accounts;
        this.audit = audit;
    }

    public TokenExchangeResponse exchange(TokenExchangeRequest request) {
        if (request == null) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "请求参数不合法");
        }
        requireGrant(request);
        List<String> scopes = parseScopes(request.scope());
        Duration ttl = ttlFor(scopes);
        String traceId = requireTraceId(request.traceId());
        String subject = request.subjectToken() == null ? "" : request.subjectToken().trim();
        if (subject.isEmpty()) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "访问令牌无效");
        }
        rejectIfDelegation(subject);
        AccessTokenClaims claims;
        try {
            claims = jwt.parse(subject);
        } catch (JwtException | IllegalArgumentException ex) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "访问令牌无效");
        }
        Long previous = TenantContext.get();
        TenantContext.set(claims.tenantId());
        try {
            if (sessions.accessTokenRevoked(claims.jti())) {
                auditDenied(claims, "revoked", scopes, traceId);
                throw ApiException.unauthorized(ErrorCode.TOKEN_REVOKED, "登录已失效");
            }
            ActiveAccount account = accounts.load(claims.tenantId(), claims.userId()).orElse(null);
            if (account == null
                    || account.status() != 1
                    || account.scopeVer() != claims.scopeVer()
                    || account.deptId() != claims.deptId()
                    || account.tenantId() != claims.tenantId()) {
                auditDenied(claims, "stale", scopes, traceId);
                throw ApiException.unauthorized(ErrorCode.TOKEN_REVOKED, "登录已失效");
            }
            Instant now = Instant.now();
            Instant expiresAt = now.plus(ttl);
            String token = delegation.issue(
                    account,
                    UUID.randomUUID().toString(),
                    now,
                    expiresAt,
                    scopes,
                    traceId);
            TeamPrincipal principal = TeamPrincipal.from(account);
            audit.recordInNewTransaction(new AuditRecord(
                    account.tenantId(),
                    account.userId(),
                    "TOKEN_EXCHANGE",
                    "delegation",
                    Long.toString(account.userId()),
                    "SUCCESS",
                    principal.dataScope().name(),
                    Map.of(
                            "actor", DelegationJwtService.ACTOR,
                            "scope", String.join(" ", scopes),
                            "trace_id", traceId,
                            "expires_in", ttl.toSeconds()),
                    null));
            return new TokenExchangeResponse(
                    token,
                    ACCESS_TOKEN_TYPE,
                    "Bearer",
                    ttl.toSeconds(),
                    String.join(" ", scopes),
                    false);
        } finally {
            if (previous == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previous);
            }
        }
    }

    private static void requireGrant(TokenExchangeRequest request) {
        if (!GRANT_TYPE.equals(request.grantType())) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "grant_type 不合法");
        }
        if (request.subjectTokenType() != null && !request.subjectTokenType().isBlank()
                && !ACCESS_TOKEN_TYPE.equals(request.subjectTokenType())) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "subject_token_type 不合法");
        }
        if (request.requestedTokenType() != null && !request.requestedTokenType().isBlank()
                && !ACCESS_TOKEN_TYPE.equals(request.requestedTokenType())) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "requested_token_type 不合法");
        }
        if (!DelegationJwtService.ACTOR.equals(request.actor())) {
            throw ApiException.forbidden("actor 不合法");
        }
        if (Boolean.TRUE.equals(request.reexchangeable())) {
            throw ApiException.forbidden("委托令牌不可再交换");
        }
    }

    private static List<String> parseScopes(String scope) {
        if (scope == null || scope.isBlank()) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "scope 不能为空");
        }
        LinkedHashSet<String> values = new LinkedHashSet<>();
        for (String part : scope.trim().split("\\s+")) {
            if (!part.isBlank()) {
                values.add(part);
            }
        }
        if (values.isEmpty()) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "scope 不能为空");
        }
        return List.copyOf(values);
    }

    private static Duration ttlFor(List<String> scopes) {
        boolean read = false;
        boolean write = false;
        for (String scope : scopes) {
            if (READ_SCOPES.contains(scope)) {
                read = true;
            } else if (WRITE_SCOPES.contains(scope)) {
                write = true;
            } else {
                throw ApiException.forbidden("scope 不合法");
            }
        }
        if (read && write) {
            throw ApiException.forbidden("不能混用只读与写 scope");
        }
        if (write) {
            if (scopes.size() != 1) {
                throw ApiException.forbidden("一次只换一个写 scope");
            }
            return WRITE_TTL;
        }
        return READ_TTL;
    }

    private static String requireTraceId(String traceId) {
        if (traceId == null || traceId.isBlank() || traceId.length() > 64) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "trace_id 不合法");
        }
        return traceId.trim();
    }

    private static void rejectIfDelegation(String subject) {
        JsonNode payload;
        try {
            payload = JwtService.peekPayload(subject);
        } catch (JwtException ex) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "访问令牌无效");
        }
        if (payload.hasNonNull("act") || payload.path("reexchangeable").asBoolean(false)) {
            throw ApiException.forbidden("委托令牌不能再次交换");
        }
    }

    private void auditDenied(AccessTokenClaims claims, String reason, List<String> scopes, String traceId) {
        audit.recordInNewTransaction(new AuditRecord(
                claims.tenantId(),
                claims.userId(),
                "TOKEN_EXCHANGE",
                "delegation",
                Long.toString(claims.userId()),
                "DENIED",
                null,
                Map.of(
                        "reason", reason,
                        "scope", String.join(" ", new ArrayList<>(scopes)),
                        "trace_id", traceId),
                null));
    }
}
