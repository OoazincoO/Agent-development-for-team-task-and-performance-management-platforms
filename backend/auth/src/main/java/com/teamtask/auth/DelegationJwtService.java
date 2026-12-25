package com.teamtask.auth;

import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.TeamPrincipal;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Date;
import java.util.List;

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
}
