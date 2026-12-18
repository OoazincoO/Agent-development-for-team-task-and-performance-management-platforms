package com.teamtask.aiassistant.security;

import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

@Component
@Conditional(NotLocalOrTest.class)
public class Rs256AccessTokenVerifier implements AccessTokenVerifier {

    private final PublicKey publicKey;
    private final String issuer;

    @Autowired
    public Rs256AccessTokenVerifier(AiProperties properties) {
        this(load(properties.getSecurity().getJwt().getPublicKeyPath()), properties.getSecurity().getJwt().getIssuer());
    }

    Rs256AccessTokenVerifier(PublicKey publicKey, String issuer) {
        this.publicKey = publicKey;
        this.issuer = issuer == null || issuer.isBlank() ? "teamtask" : issuer;
    }

    @Override
    public UserPrincipal verify(String token, Instant now) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(publicKey)
                    .requireIssuer(issuer)
                    .clockSkewSeconds(60)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            long userId = Long.parseLong(claims.getSubject());
            long tenantId = Long.parseLong(text(claims, "tid"));
            long deptId = Long.parseLong(text(claims, "dept"));
            Set<String> roles = roles(claims.get("roles"));
            int scopeVer = claims.get("scope_ver") instanceof Number number ? number.intValue() : 1;
            String scope = dataScope(roles);
            Set<Long> visible = "ALL".equals(scope) ? Set.of() : Set.of(deptId);
            String primary = roles.contains("SUPER_ADMIN") ? "SUPER_ADMIN"
                    : roles.contains("DEPT_LEADER") ? "DEPT_LEADER" : "EMPLOYEE";
            return new UserPrincipal(userId, tenantId, deptId, primary, scopeVer, "", scope, visible, roles)
                    .withJti(claims.getId());
        } catch (AiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
        }
    }

    static String dataScope(Set<String> roles) {
        if (roles.contains("SUPER_ADMIN")) {
            return "ALL";
        }
        if (roles.contains("DEPT_LEADER")) {
            return "DEPT_AND_SUB";
        }
        return "SELF";
    }

    private static Set<String> roles(Object raw) {
        Set<String> roles = new LinkedHashSet<>();
        if (raw instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null && !item.toString().isBlank()) {
                    roles.add(item.toString());
                }
            }
        }
        if (roles.isEmpty()) {
            throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
        }
        return Set.copyOf(roles);
    }

    private static String text(Claims claims, String name) {
        Object value = claims.get(name);
        if (value == null || value.toString().isBlank()) {
            throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
        }
        return value.toString();
    }

    private static PublicKey load(String path) {
        try {
            String pem = Files.readString(Path.of(path));
            String body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] decoded = Base64.getDecoder().decode(body);
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decoded));
        } catch (Exception ex) {
            throw new IllegalStateException("无法读取 JWT 公钥", ex);
        }
    }
}
