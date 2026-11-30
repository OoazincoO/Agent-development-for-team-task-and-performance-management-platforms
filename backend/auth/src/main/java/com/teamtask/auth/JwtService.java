package com.teamtask.auth;

import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.TeamPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Date;

@Service
public class JwtService {

    private final JwtProperties properties;
    private final JwtKeyMaterial keys;

    public JwtService(JwtProperties properties) {
        this.properties = properties;
        if (properties.getAccessTokenTtl().compareTo(java.time.Duration.ofMinutes(15)) > 0) {
            throw new IllegalStateException("access token ttl must be 15 minutes or less");
        }
        this.keys = JwtKeyMaterial.load(properties);
    }

    public String issue(ActiveAccount account, String jti, Instant issuedAt, Instant expiresAt) {
        TeamPrincipal principal = TeamPrincipal.from(account);
        return Jwts.builder()
                .header().type("JWT").and()
                .issuer(properties.getIssuer())
                .subject(Long.toString(account.userId()))
                .claim("tid", Long.toString(account.tenantId()))
                .claim("dept", Long.toString(account.deptId()))
                .claim("roles", principal.displayedRoles())
                .claim("scope_ver", account.scopeVer())
                .id(jti)
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .signWith(keys.privateKey(), Jwts.SIG.RS256)
                .compact();
    }

    public AccessTokenClaims parse(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(keys.publicKey())
                .requireIssuer(properties.getIssuer())
                .clockSkewSeconds(60)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        String jti = claims.getId();
        if (jti == null || jti.isBlank() || claims.getExpiration() == null) {
            throw new io.jsonwebtoken.JwtException("missing jti");
        }
        return new AccessTokenClaims(
                Long.parseLong(claims.getSubject()),
                Long.parseLong(claims.get("tid", String.class)),
                Long.parseLong(claims.get("dept", String.class)),
                claims.get("scope_ver", Integer.class),
                jti,
                claims.getExpiration().toInstant());
    }
}
