package com.teamtask.aiassistant.security;

public interface RevokedJtiStore {

    /**
     * 与后端 {@code RefreshTokenService.accessTokenRevoked} 相同：键为 {@code tt:revoked-jti:<jti>}。
     * Redis 不可达时抛出运行时异常，调用方必须拒绝请求。
     */
    boolean isRevoked(String jti);
}
