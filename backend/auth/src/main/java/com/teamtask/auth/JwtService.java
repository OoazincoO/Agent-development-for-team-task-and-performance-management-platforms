package com.teamtask.auth;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.TeamPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

@Service
public class JwtService {

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private final JwtProperties properties;
    private final JwtKeyMaterial keys;

    public JwtService(JwtProperties properties, JwtKeyMaterial keys) {
        this.properties = properties;
        if (properties.getAccessTokenTtl().compareTo(java.time.Duration.ofMinutes(15)) > 0) {
            throw new IllegalStateException("access token ttl must be 15 minutes or less");
        }
        this.keys = keys;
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
        requireRs256(token);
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
        if (claims.get("act") != null) {
            throw new io.jsonwebtoken.JwtException("delegation token");
        }
        return new AccessTokenClaims(
                Long.parseLong(claims.getSubject()),
                Long.parseLong(claims.get("tid", String.class)),
                Long.parseLong(claims.get("dept", String.class)),
                claims.get("scope_ver", Integer.class),
                jti,
                claims.getExpiration().toInstant());
    }

    static void requireRs256(String token) {
        int dot = token == null ? -1 : token.indexOf('.');
        int second = dot < 0 ? -1 : token.indexOf('.', dot + 1);
        if (dot <= 0 || second < 0) {
            throw new io.jsonwebtoken.JwtException("malformed token");
        }
        String segment = token.substring(0, dot);
        int pad = (4 - segment.length() % 4) % 4;
        JsonNode header;
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(segment + "=".repeat(pad));
            header = JSON.readTree(new String(decoded, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException | java.io.IOException ex) {
            throw new io.jsonwebtoken.JwtException("malformed token", ex);
        }
        if (header == null || !header.isObject()) {
            throw new io.jsonwebtoken.JwtException("malformed token");
        }
        JsonNode alg = header.get("alg");
        if (alg == null || !alg.isTextual() || !"RS256".equals(alg.textValue())) {
            throw new io.jsonwebtoken.JwtException("unsupported alg");
        }
    }

    public static JsonNode peekPayload(String token) {
        int dot = token == null ? -1 : token.indexOf('.');
        int second = dot < 0 ? -1 : token.indexOf('.', dot + 1);
        if (dot <= 0 || second < 0 || second == token.length() - 1) {
            throw new io.jsonwebtoken.JwtException("malformed token");
        }
        String segment = token.substring(dot + 1, second);
        int pad = (4 - segment.length() % 4) % 4;
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(segment + "=".repeat(pad));
            JsonNode payload = JSON.readTree(new String(decoded, StandardCharsets.UTF_8));
            if (payload == null || !payload.isObject()) {
                throw new io.jsonwebtoken.JwtException("malformed token");
            }
            return payload;
        } catch (IllegalArgumentException | java.io.IOException ex) {
            throw new io.jsonwebtoken.JwtException("malformed token", ex);
        }
    }
}
