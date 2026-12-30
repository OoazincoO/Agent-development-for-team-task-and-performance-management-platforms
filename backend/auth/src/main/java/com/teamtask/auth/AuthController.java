package com.teamtask.auth;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.ClientRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "认证")
public class AuthController {

    private final LoginService logins;
    private final CaptchaService captcha;
    private final RefreshTokenService sessions;
    private final AuthCookies cookies;
    private final TokenExchangeService tokenExchange;
    private final com.teamtask.common.audit.AuditSink audit;

    public AuthController(
            LoginService logins,
            CaptchaService captcha,
            RefreshTokenService sessions,
            AuthCookies cookies,
            TokenExchangeService tokenExchange,
            com.teamtask.common.audit.AuditSink audit) {
        this.logins = logins;
        this.captcha = captcha;
        this.sessions = sessions;
        this.cookies = cookies;
        this.tokenExchange = tokenExchange;
        this.audit = audit;
    }

    @PostMapping("/login")
    @Operation(summary = "账号密码登录。访问令牌在响应体，刷新令牌在 HttpOnly Cookie")
    public LoginResponse login(
            @Valid @RequestBody LoginRequest request,
            HttpServletResponse response) {
        IssuedSession session = logins.login(request);
        cookies.write(response, session.refreshToken(), session.csrfToken());
        return session.toResponse();
    }

    @GetMapping("/captcha")
    @Operation(summary = "获取登录验证码。连续失败达到阈值后登录必须带上它")
    public CaptchaResponse captcha() {
        ClientRequest.Info info = ClientRequest.get();
        return captcha.issue(info == null ? null : info.ip());
    }

    @PostMapping("/refresh")
    @Operation(summary = "轮换刷新令牌并签发新的访问令牌")
    public LoginResponse refresh(HttpServletRequest request, HttpServletResponse response) {
        cookies.verifyCsrf(request);
        String refresh = cookies.readRefresh(request);
        if (refresh == null || refresh.isBlank()) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "缺少刷新令牌");
        }
        IssuedSession session = sessions.rotate(refresh);
        cookies.write(response, session.refreshToken(), session.csrfToken());
        return session.toResponse();
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "退出登录。用刷新令牌 Cookie 和 X-CSRF-Token 认证，不要求访问令牌仍然有效")
    public void logout(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        cookies.verifyCsrf(request);
        if (authentication instanceof TeamAuthentication team) {
            sessions.revokeAccessToken(team.jti(), team.accessExpiresAt());
        }
        sessions.revokePresented(cookies.readRefresh(request)).ifPresent(session -> {
            com.teamtask.common.tenant.TenantContext.set(session.tenantId());
            try {
                audit.recordInNewTransaction(new com.teamtask.common.audit.AuditRecord(
                        session.tenantId(),
                        session.userId(),
                        "LOGOUT",
                        "session",
                        Long.toString(session.userId()),
                        "SUCCESS",
                        null,
                        java.util.Map.of(),
                        null));
            } finally {
                com.teamtask.common.tenant.TenantContext.clear();
            }
        });
        cookies.clear(response);
    }

    @PostMapping("/token-exchange")
    @Operation(summary = "RFC 8693 风格委托令牌交换。仅接受原始用户访问令牌，签发不可再交换的短期委托令牌")
    public TokenExchangeResponse tokenExchange(@RequestBody TokenExchangeRequest request) {
        return tokenExchange.exchange(request);
    }

    @GetMapping("/me")
    @Operation(summary = "当前登录用户")
    @SecurityRequirement(name = "bearerAuth")
    public MeResponse me(Authentication authentication) {
        TeamPrincipal principal = principal(authentication);
        ActiveAccount account = new ActiveAccount(
                principal.userId(),
                principal.tenantId(),
                principal.deptId(),
                principal.name(),
                1,
                principal.scopeVer(),
                principal.platformAdmin(),
                principal.roles(),
                principal.permissions());
        return MeResponse.from(account);
    }

    private static TeamPrincipal principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof TeamPrincipal principal)) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "未登录");
        }
        return principal;
    }
}
