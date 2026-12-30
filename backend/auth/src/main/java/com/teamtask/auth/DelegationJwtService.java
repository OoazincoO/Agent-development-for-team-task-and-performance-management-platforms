package com.teamtask.auth;

import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.TeamPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
public class DelegationJwtService {

    public static final String ACTOR = "ai-assistant";

    private final JwtProperties properties;
    private final DelegationKeyMaterial keys;

    public DelegationJwtService(JwtProperties properties, DelegationKeyMaterial keys) {
        this.properties = properties;
        this.keys = keys;
    }

    public String issue(
            ActiveAccount account,
            String jti,
            Instant issuedAt,
            Instant expiresAt,
            List<String> scopes,
            String traceId) {
        TeamPrincipal principal = TeamPrincipal.from(account);
        return Jwts.builder()
                .header().type("JWT").and()
                .issuer(properties.getIssuer())
                .subject(Long.toString(account.userId()))
                .claim("tid", Long.toString(account.tenantId()))
                .claim("tenant_id", Long.toString(account.tenantId()))
                .claim("dept", Long.toString(account.deptId()))
                .claim("roles", principal.displayedRoles())
                .claim("data_scope", principal.dataScope().name())
                .claim("scope", String.join(" ", scopes))
                .claim("scope_ver", account.scopeVer())
                .claim("act", ACTOR)
                .claim("trace_id", traceId)
                .id(jti)
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .signWith(keys.keys().privateKey(), Jwts.SIG.RS256)
                .compact();
    }

    public DelegationTokenClaims parse(String token) {
        JwtService.requireRs256(token);
        Claims claims = Jwts.parser()
                .verifyWith(keys.keys().publicKey())
                .requireIssuer(properties.getIssuer())
                .clockSkewSeconds(60)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        String jti = claims.getId();
        String actor = text(claims, "act");
        String traceId = text(claims, "trace_id");
        String tenantId = text(claims, "tid");
        String tenantClaim = text(claims, "tenant_id");
        if (jti == null || jti.isBlank() || claims.getExpiration() == null) {
            throw new io.jsonwebtoken.JwtException("missing jti");
        }
        if (!ACTOR.equals(actor)) {
            throw new io.jsonwebtoken.JwtException("invalid actor");
        }
        if (!tenantId.equals(tenantClaim)) {
            throw new io.jsonwebtoken.JwtException("tenant mismatch");
        }
        Set<String> scopes = scopes(claims.get("scope"));
        if (scopes.isEmpty()) {
            throw new io.jsonwebtoken.JwtException("missing scope");
        }
        Integer scopeVer = claims.get("scope_ver", Integer.class);
        if (scopeVer == null) {
            throw new io.jsonwebtoken.JwtException("missing scope_ver");
        }
        return new DelegationTokenClaims(
                Long.parseLong(claims.getSubject()),
                Long.parseLong(tenantId),
                Long.parseLong(text(claims, "dept")),
                scopeVer,
                jti,
                claims.getExpiration().toInstant(),
                actor,
                traceId,
                scopes);
    }

    private static String text(Claims claims, String name) {
        Object value = claims.get(name);
        if (value == null || value.toString().isBlank()) {
            throw new io.jsonwebtoken.JwtException("missing " + name);
        }
        return value.toString();
    }

    private static Set<String> scopes(Object raw) {
        Set<String> scopes = new LinkedHashSet<>();
        if (raw instanceof String text) {
            for (String part : text.trim().split("\\s+")) {
                if (!part.isBlank()) {
                    scopes.add(part);
                }
            }
        }
        return Set.copyOf(scopes);
    }
}
