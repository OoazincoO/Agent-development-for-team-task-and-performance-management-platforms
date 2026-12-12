package com.teamtask.auth;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.ActiveAccountLoader;
import com.teamtask.common.security.SessionRevoker;
import com.teamtask.common.tenant.TenantContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class RefreshTokenService implements SessionRevoker {

    private static final String CONSUME = """
            local key = KEYS[1]
            local revokedPrefix = ARGV[1]
            if redis.call('EXISTS', key) == 0 then
              return 'MISSING'
            end
            local family = redis.call('HGET', key, 'familyId')
            if redis.call('EXISTS', revokedPrefix .. family) == 1 then
              return 'REVOKED|' .. family
            end
            local used = redis.call('HGET', key, 'used')
            if used == '1' then
              return 'REUSE|' .. family
            end
            redis.call('HSET', key, 'used', '1')
            return 'OK|' .. family
              .. '|' .. redis.call('HGET', key, 'userId')
              .. '|' .. redis.call('HGET', key, 'tenantId')
              .. '|' .. redis.call('HGET', key, 'scopeVer')
            """;

    private final StringRedisTemplate redis;
    private final RefreshProperties properties;
    private final JwtProperties jwtProperties;
    private final ActiveAccountLoader accounts;
    private final JwtService jwt;
    private final SecureRandom random = new SecureRandom();
    private final DefaultRedisScript<String> consumeScript;

    public RefreshTokenService(
            StringRedisTemplate redis,
            RefreshProperties properties,
            JwtProperties jwtProperties,
            ActiveAccountLoader accounts,
            JwtService jwt) {
        this.redis = redis;
        this.properties = properties;
        this.jwtProperties = jwtProperties;
        this.accounts = accounts;
        this.jwt = jwt;
        this.consumeScript = new DefaultRedisScript<>();
        this.consumeScript.setResultType(String.class);
        this.consumeScript.setScriptText(CONSUME);
    }

    public IssuedSession issue(ActiveAccount account) {
        String jti = UUID.randomUUID().toString();
        Instant now = Instant.now();
        Instant exp = now.plus(jwtProperties.getAccessTokenTtl());
        String access = jwt.issue(account, jti, now, exp);
        String refresh = mint(UUID.randomUUID().toString(), account, jti, exp);
        return new IssuedSession(access, Duration.between(now, exp).toSeconds(), refresh, randomToken(), account);
    }

    public IssuedSession rotate(String rawRefreshToken) {
        String hash = sha256(rawRefreshToken);
        String key = refreshKey(hash);
        String result = redis.execute(consumeScript, List.of(key), "tt:family-revoked:");
        if (result == null || result.equals("MISSING") || result.startsWith("REVOKED")) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "刷新令牌无效");
        }
        String[] parts = result.split("\\|");
        if (result.startsWith("REUSE")) {
            revokeFamily(parts[1]);
            throw ApiException.unauthorized(ErrorCode.REFRESH_REUSED, "刷新令牌已重复使用，会话已全部失效");
        }
        long userId = Long.parseLong(parts[2]);
        long tenantId = Long.parseLong(parts[3]);
        int scopeVer = Integer.parseInt(parts[4]);
        String familyId = parts[1];
        try {
            ActiveAccount account = load(tenantId, userId);
            if (account.status() != 1 || account.scopeVer() != scopeVer) {
                revokeUser(tenantId, userId);
                throw ApiException.unauthorized(ErrorCode.TOKEN_REVOKED, "登录已失效");
            }
            String jti = UUID.randomUUID().toString();
            Instant now = Instant.now();
            Instant exp = now.plus(jwtProperties.getAccessTokenTtl());
            String access = jwt.issue(account, jti, now, exp);
            String refresh = mint(familyId, account, jti, exp);
            return new IssuedSession(access, Duration.between(now, exp).toSeconds(), refresh, randomToken(), account);
        } catch (RuntimeException ex) {
            if (!(ex instanceof ApiException api) || !ErrorCode.TOKEN_REVOKED.equals(api.code())) {
                redis.opsForHash().put(key, "used", "0");
            }
            throw ex;
        }
    }

    public Optional<PresentedSession> revokePresented(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return Optional.empty();
        }
        String key = refreshKey(sha256(rawRefreshToken));
        Object family = redis.opsForHash().get(key, "familyId");
        Object userId = redis.opsForHash().get(key, "userId");
        Object tenantId = redis.opsForHash().get(key, "tenantId");
        if (family == null || userId == null || tenantId == null) {
            return Optional.empty();
        }
        long tenant = Long.parseLong(tenantId.toString());
        long user = Long.parseLong(userId.toString());
        revokeFamily(family.toString());
        redis.opsForSet().remove(userFamiliesKey(tenant, user), family.toString());
        return Optional.of(new PresentedSession(tenant, user));
    }

    public record PresentedSession(long tenantId, long userId) {
    }

    @Override
    public void revokeUser(long tenantId, long userId) {
        String userKey = userFamiliesKey(tenantId, userId);
        Set<String> families = redis.opsForSet().members(userKey);
        if (families != null) {
            for (String familyId : families) {
                revokeFamily(familyId);
            }
        }
        redis.delete(userKey);
    }

    @Override
    public void revokeFamily(String familyId) {
        String familyKey = "tt:family:" + familyId;
        Set<String> hashes = redis.opsForSet().members(familyKey);
        if (hashes != null) {
            for (String hash : hashes) {
                String key = refreshKey(hash);
                Object jti = redis.opsForHash().get(key, "accessJti");
                Object exp = redis.opsForHash().get(key, "accessExp");
                if (jti != null) {
                    Instant expiresAt = exp == null
                            ? Instant.now().plus(jwtProperties.getAccessTokenTtl())
                            : Instant.ofEpochSecond(Long.parseLong(exp.toString()));
                    revokeAccessToken(jti.toString(), expiresAt);
                }
                redis.delete(key);
            }
        }
        redis.opsForValue().set("tt:family-revoked:" + familyId, "1", properties.getTtl());
        redis.delete(familyKey);
    }

    @Override
    public void revokeAccessToken(String jti, Instant expiresAt) {
        Duration remaining = Duration.between(Instant.now(), expiresAt);
        if (remaining.isNegative() || remaining.isZero()) {
            return;
        }
        redis.opsForValue().set("tt:revoked-jti:" + jti, "1", remaining);
    }

    public boolean accessTokenRevoked(String jti) {
        return Boolean.TRUE.equals(redis.hasKey("tt:revoked-jti:" + jti));
    }

    private String mint(String familyId, ActiveAccount account, String accessJti, Instant accessExpiresAt) {
        String raw = randomToken();
        String hash = sha256(raw);
        Map<String, String> fields = Map.of(
                "familyId", familyId,
                "userId", Long.toString(account.userId()),
                "tenantId", Long.toString(account.tenantId()),
                "deptId", Long.toString(account.deptId()),
                "scopeVer", Integer.toString(account.scopeVer()),
                "accessJti", accessJti,
                "accessExp", Long.toString(accessExpiresAt.getEpochSecond()),
                "used", "0");
        String key = refreshKey(hash);
        redis.opsForHash().putAll(key, fields);
        redis.expire(key, properties.getTtl());
        redis.opsForSet().add("tt:family:" + familyId, hash);
        redis.expire("tt:family:" + familyId, properties.getTtl());
        String userKey = userFamiliesKey(account.tenantId(), account.userId());
        redis.opsForSet().add(userKey, familyId);
        redis.expire(userKey, properties.getTtl());
        return raw;
    }

    private ActiveAccount load(long tenantId, long userId) {
        Long previous = TenantContext.get();
        TenantContext.set(tenantId);
        try {
            return accounts.load(tenantId, userId)
                    .orElseThrow(() -> ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "刷新令牌无效"));
        } finally {
            if (previous == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previous);
            }
        }
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String refreshKey(String hash) {
        return "tt:refresh:" + hash;
    }

    private static String userFamiliesKey(long tenantId, long userId) {
        return "tt:user-families:" + tenantId + ":" + userId;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
