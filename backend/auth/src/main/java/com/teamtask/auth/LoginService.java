package com.teamtask.auth;

import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.crypto.FieldCrypto;
import com.teamtask.common.crypto.Totp;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.error.ErrorDetail;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.ActiveAccountLoader;
import com.teamtask.common.tenant.TenantContext;
import com.teamtask.common.web.ClientRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class LoginService {

    private final LoginRepository logins;
    private final ActiveAccountLoader accounts;
    private final PasswordEncoder passwords;
    private final FieldCrypto crypto;
    private final StringRedisTemplate redis;
    private final LoginSecurityProperties security;
    private final RefreshTokenService sessions;
    private final AuditSink audit;
    private final String dummyHash;

    public LoginService(
            LoginRepository logins,
            ActiveAccountLoader accounts,
            PasswordEncoder passwords,
            FieldCrypto crypto,
            StringRedisTemplate redis,
            LoginSecurityProperties security,
            RefreshTokenService sessions,
            AuditSink audit) {
        this.logins = logins;
        this.accounts = accounts;
        this.passwords = passwords;
        this.crypto = crypto;
        this.redis = redis;
        this.security = security;
        this.sessions = sessions;
        this.audit = audit;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    public IssuedSession login(LoginRequest request) {
        limitIp();
        String tenantCode = request.tenantCode().trim().toLowerCase(Locale.ROOT);
        String email = FieldCrypto.normalizeEmail(request.email());
        String hmac = HexFormat.of().formatHex(crypto.hmac(email));
        if (Boolean.TRUE.equals(redis.hasKey(lockKey(tenantCode, hmac)))) {
            throw ApiException.unauthorized(ErrorCode.ACCOUNT_LOCKED, "登录失败次数过多，请 15 分钟后再试");
        }
        long fails = currentFailures(tenantCode, hmac);
        if (fails >= security.getCaptchaAfterFailures()) {
            if (request.captchaId() == null || request.captchaId().isBlank()
                    || request.captchaCode() == null || request.captchaCode().isBlank()) {
                throw ApiException.badRequest(ErrorCode.CAPTCHA_REQUIRED, "请填写验证码");
            }
            if (!captchaMatches(request)) {
                long updated = incrementFailure(tenantCode, hmac);
                auditFailure(tenantCode, null, "captcha");
                throw failure(updated, ErrorCode.CAPTCHA_INVALID, "验证码错误");
            }
        }
        LoginMatch match = logins.resolve(tenantCode, crypto.hmac(email)).orElse(null);
        boolean passwordOk = passwords.matches(request.password(), match == null ? dummyHash : match.passwordHash());
        if (match == null || !passwordOk) {
            long updated = incrementFailure(tenantCode, hmac);
            auditFailure(tenantCode, match == null ? null : match.userId(), "bad_password");
            throw failure(updated, ErrorCode.INVALID_CREDENTIALS, "账号或密码错误");
        }
        if (match.status() != 1) {
            auditInTenant(match.tenantId(), match.userId(), "LOGIN_FAILURE", "FAILURE", Map.of("reason", "disabled"));
            throw ApiException.unauthorized(ErrorCode.ACCOUNT_DISABLED, "账号已停用");
        }
        ActiveAccount account = loadAccount(match.tenantId(), match.userId());
        if (account.status() != 1) {
            throw ApiException.unauthorized(ErrorCode.ACCOUNT_DISABLED, "账号已停用");
        }
        verifyTotp(match, account, request.otp(), tenantCode, hmac);
        redis.delete(failKey(tenantCode, hmac));
        auditInTenant(account.tenantId(), account.userId(), "LOGIN_SUCCESS", "SUCCESS", Map.of());
        return sessions.issue(account);
    }

    private void verifyTotp(LoginMatch match, ActiveAccount account, String otp, String tenantCode, String hmac) {
        boolean required = account.superAdmin() || account.platformAdmin() || match.totpEnabled();
        if (!required) {
            return;
        }
        if (otp == null || otp.isBlank()) {
            throw ApiException.unauthorized(ErrorCode.TOTP_REQUIRED, "需要二次验证码");
        }
        if (match.totpSecretEnc() == null) {
            throw ApiException.unauthorized(ErrorCode.TOTP_REQUIRED, "账号需要二次验证但尚未配置");
        }
        Long step = Totp.matchingStep(crypto.decrypt(match.totpSecretEnc()), otp.trim(), Instant.now());
        if (step == null) {
            long updated = incrementFailure(tenantCode, hmac);
            auditInTenant(match.tenantId(), match.userId(), "LOGIN_FAILURE", "FAILURE", Map.of("reason", "bad_otp"));
            throw failure(updated, ErrorCode.TOTP_INVALID, "二次验证码错误");
        }
        String key = "tt:totp:step:" + account.tenantId() + ":" + account.userId();
        String previous = redis.opsForValue().get(key);
        if (previous != null && step.equals(Long.valueOf(previous))) {
            throw ApiException.unauthorized(ErrorCode.TOTP_REUSED, "二次验证码已使用");
        }
        redis.opsForValue().set(key, Long.toString(step), Duration.ofSeconds(90));
    }

    private boolean captchaMatches(LoginRequest request) {
        String stored = redis.opsForValue().getAndDelete("tt:captcha:" + request.captchaId().trim());
        return stored != null && stored.equalsIgnoreCase(request.captchaCode().trim());
    }

    private void limitIp() {
        ClientRequest.Info info = ClientRequest.get();
        String ip = info == null || info.ip() == null ? "unknown" : info.ip();
        String key = "tt:login:ip:" + ip;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, security.getIpWindow());
        }
        if (count != null && count > security.getIpMaxAttempts()) {
            throw ApiException.tooMany("登录尝试过于频繁");
        }
    }

    private long currentFailures(String tenantCode, String hmac) {
        String value = redis.opsForValue().get(failKey(tenantCode, hmac));
        return value == null ? 0 : Long.parseLong(value);
    }

    private long incrementFailure(String tenantCode, String hmac) {
        String key = failKey(tenantCode, hmac);
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, security.getLockDuration());
        }
        long value = count == null ? 1 : count;
        if (value >= security.getMaxFailures()) {
            redis.opsForValue().set(lockKey(tenantCode, hmac), "1", security.getLockDuration());
            redis.delete(key);
        }
        return value;
    }

    private ApiException failure(long fails, String code, String message) {
        if (fails >= security.getMaxFailures()) {
            return ApiException.unauthorized(ErrorCode.ACCOUNT_LOCKED, "登录失败次数过多，请 15 分钟后再试");
        }
        List<ErrorDetail> details = fails >= security.getCaptchaAfterFailures()
                ? List.of(new ErrorDetail("captchaRequired", "true"))
                : List.of();
        return new ApiException(401, code, message, details);
    }

    private ActiveAccount loadAccount(long tenantId, long userId) {
        Long previous = TenantContext.get();
        TenantContext.set(tenantId);
        try {
            return accounts.load(tenantId, userId)
                    .orElseThrow(() -> ApiException.unauthorized(ErrorCode.INVALID_CREDENTIALS, "账号或密码错误"));
        } finally {
            if (previous == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previous);
            }
        }
    }

    private void auditFailure(String tenantCode, Long userId, String reason) {
        logins.findTenantId(tenantCode).ifPresent(tenantId ->
                auditInTenant(tenantId, userId, "LOGIN_FAILURE", "FAILURE", Map.of("reason", reason)));
    }

    private void auditInTenant(long tenantId, Long userId, String action, String result, Map<String, Object> detail) {
        Long previous = TenantContext.get();
        TenantContext.set(tenantId);
        try {
            audit.recordInNewTransaction(new AuditRecord(
                    tenantId, userId, action, "session", userId == null ? null : Long.toString(userId),
                    result, null, detail, null));
        } finally {
            if (previous == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previous);
            }
        }
    }

    private static String failKey(String tenantCode, String hmac) {
        return "tt:login:fail:" + tenantCode + ":" + hmac;
    }

    private static String lockKey(String tenantCode, String hmac) {
        return "tt:login:lock:" + tenantCode + ":" + hmac;
    }
}
