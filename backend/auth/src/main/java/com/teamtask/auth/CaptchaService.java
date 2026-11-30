package com.teamtask.auth;

import com.teamtask.common.error.ApiException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.UUID;

@Service
public class CaptchaService {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final StringRedisTemplate redis;
    private final LoginSecurityProperties properties;
    private final SecureRandom random = new SecureRandom();

    public CaptchaService(StringRedisTemplate redis, LoginSecurityProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public CaptchaResponse issue(String ip) {
        String limitKey = "tt:captcha:ip:" + (ip == null ? "unknown" : ip);
        Long count = redis.opsForValue().increment(limitKey);
        if (count != null && count == 1L) {
            redis.expire(limitKey, Duration.ofMinutes(1));
        }
        if (count != null && count > properties.getCaptchaIpMaxPerMinute()) {
            throw ApiException.tooMany("验证码获取过于频繁");
        }
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        String id = UUID.randomUUID().toString();
        redis.opsForValue().set("tt:captcha:" + id, code.toString(), Duration.ofMinutes(5));
        String svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="160" height="48">
                  <rect width="100%%" height="100%%" fill="#f4f1ea"/>
                  <text x="16" y="32" font-size="24" font-family="monospace" letter-spacing="4">%s</text>
                </svg>
                """.formatted(code);
        return new CaptchaResponse(id, svg);
    }

    public boolean consume(String captchaId, String captchaCode) {
        if (captchaId == null || captchaId.isBlank() || captchaCode == null || captchaCode.isBlank()) {
            return false;
        }
        String stored = redis.opsForValue().getAndDelete("tt:captcha:" + captchaId.trim());
        return stored != null && stored.equalsIgnoreCase(captchaCode.trim());
    }
}
