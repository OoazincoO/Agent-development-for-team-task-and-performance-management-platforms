package com.teamtask.aiassistant.security;

import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * local/test 默认仍校验演示 HS256 令牌。配置了后端 JWT 公钥后，同时接受认证服务签发的 RS256，
 * 便于前端用真实登录态调用 AI 助手，而不改 backend/auth。
 */
@Component
@Primary
@Conditional(LocalOrTestOnly.class)
public class LocalAccessTokenVerifier implements AccessTokenVerifier {

    private final HmacAccessTokenVerifier hmac;
    private final Rs256AccessTokenVerifier rs256;

    public LocalAccessTokenVerifier(HmacAccessTokenVerifier hmac, AiProperties properties) {
        this.hmac = hmac;
        this.rs256 = rs256OrNull(properties);
    }

    @Override
    public UserPrincipal verify(String token, Instant now) {
        if (rs256 != null && looksLikeJwt(token)) {
            try {
                return rs256.verify(token, now);
            } catch (AiException ignored) {
                // 继续尝试本地演示 HMAC，避免打断现有脚本。
            }
        }
        return hmac.verify(token, now);
    }

    private static Rs256AccessTokenVerifier rs256OrNull(AiProperties properties) {
        String path = properties.getSecurity().getJwt().getPublicKeyPath();
        if (path == null || path.isBlank() || !Files.isRegularFile(Path.of(path))) {
            return null;
        }
        return new Rs256AccessTokenVerifier(properties);
    }

    private static boolean looksLikeJwt(String token) {
        if (token == null) {
            return false;
        }
        int first = token.indexOf('.');
        int second = first < 0 ? -1 : token.indexOf('.', first + 1);
        return first > 0 && second > first;
    }
}
