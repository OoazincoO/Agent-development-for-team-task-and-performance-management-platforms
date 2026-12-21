package com.teamtask.aiassistant.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class HmacTokens {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private final ObjectMapper mapper;

    public HmacTokens(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public String issue(UserPrincipal user, String secret, Instant expiresAt) {
        String jti = user.jti() == null || user.jti().isBlank() ? UUID.randomUUID().toString() : user.jti();
        return issue(user, secret, expiresAt, jti);
    }

    public String issue(UserPrincipal user, String secret, Instant expiresAt, String jti) {
        try {
            String header = ENCODER.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
            ObjectNode payload = mapper.createObjectNode();
            payload.put("sub", user.userId());
            payload.put("tid", user.tenantId());
            payload.put("dept", user.deptId());
            payload.put("role", user.role());
            payload.put("scopeVer", user.scopeVer());
            payload.put("name", user.name());
            payload.put("exp", expiresAt.getEpochSecond());
            if (jti != null) {
                payload.put("jti", jti);
            }
            String body = ENCODER.encodeToString(mapper.writeValueAsBytes(payload));
            String signing = header + "." + body;
            return signing + "." + ENCODER.encodeToString(sign(secret, signing));
        } catch (AiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("无法签发本地令牌", ex);
        }
    }

    public UserPrincipal verify(String token, String secret, Instant now) {
        try {
            String[] parts = token == null ? new String[0] : token.split("\\.");
            if (parts.length != 3) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
            }
            byte[] expected = sign(secret, parts[0] + "." + parts[1]);
            byte[] actual = DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
            }
            JsonNode payload = mapper.readTree(DECODER.decode(parts[1]));
            long exp = payload.path("exp").asLong(0);
            if (exp <= now.getEpochSecond()) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, "登录已过期");
            }
            String role = payload.path("role").asText("");
            if (!role.equals("EMPLOYEE") && !role.equals("DEPT_LEADER") && !role.equals("SUPER_ADMIN")) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
            }
            long dept = payload.path("dept").asLong();
            String scope = switch (role) {
                case "SUPER_ADMIN" -> "ALL";
                case "DEPT_LEADER" -> "DEPT_AND_SUB";
                default -> "SELF";
            };
            Set<Long> visible = "ALL".equals(scope) ? Set.of() : Set.of(dept);
            String jti = payload.path("jti").asText("");
            return new UserPrincipal(
                    payload.path("sub").asLong(),
                    payload.path("tid").asLong(),
                    dept,
                    role,
                    payload.path("scopeVer").asInt(1),
                    payload.path("name").asText(""),
                    scope,
                    visible
            ).withJti(jti);
        } catch (AiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
        }
    }

    private static byte[] sign(String secret, String signing) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(signing.getBytes(StandardCharsets.UTF_8));
    }
}
