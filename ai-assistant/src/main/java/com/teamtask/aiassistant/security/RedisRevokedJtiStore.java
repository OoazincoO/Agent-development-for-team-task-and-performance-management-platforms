package com.teamtask.aiassistant.security;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class RedisRevokedJtiStore implements RevokedJtiStore {

    static final String PREFIX = "tt:revoked-jti:";

    private final StringRedisTemplate redis;

    public RedisRevokedJtiStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean isRevoked(String jti) {
        return Boolean.TRUE.equals(redis.hasKey(PREFIX + jti));
    }
}
