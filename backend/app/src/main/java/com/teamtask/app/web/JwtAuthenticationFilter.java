package com.teamtask.app.web;

import com.teamtask.auth.AccessTokenClaims;
import com.teamtask.auth.JwtService;
import com.teamtask.auth.RefreshTokenService;
import com.teamtask.auth.TeamAuthentication;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.error.ErrorDetail;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.ActiveAccountLoader;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.tenant.TenantContext;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwt;
    private final RefreshTokenService sessions;
    private final ActiveAccountLoader accounts;
    private final ApiErrorWriter errors;

    public JwtAuthenticationFilter(
            JwtService jwt,
            RefreshTokenService sessions,
            ActiveAccountLoader accounts,
            ApiErrorWriter errors) {
        this.jwt = jwt;
        this.sessions = sessions;
        this.accounts = accounts;
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        boolean logout = isLogout(request);
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            filterChain.doFilter(request, response);
            return;
        }
        String token = header.substring(7).trim();
        if (token.isEmpty()) {
            if (logout) {
                filterChain.doFilter(request, response);
                return;
            }
            errors.write(response, 401, ErrorCode.UNAUTHORIZED, "未登录", List.of());
            return;
        }
        try {
            AccessTokenClaims claims = jwt.parse(token);
            if (sessions.accessTokenRevoked(claims.jti())) {
                if (logout) {
                    filterChain.doFilter(request, response);
                    return;
                }
                errors.write(response, 401, ErrorCode.TOKEN_REVOKED, "登录已失效", List.of());
                return;
            }
            TenantContext.set(claims.tenantId());
            ActiveAccount account = accounts.load(claims.tenantId(), claims.userId()).orElse(null);
            if (account == null
                    || account.status() != 1
                    || account.scopeVer() != claims.scopeVer()
                    || account.deptId() != claims.deptId()
                    || account.tenantId() != claims.tenantId()) {
                if (logout) {
                    TenantContext.clear();
                    filterChain.doFilter(request, response);
                    return;
                }
                errors.write(response, 401, ErrorCode.TOKEN_REVOKED, "登录已失效", List.of());
                return;
            }
            SecurityContextHolder.getContext().setAuthentication(new TeamAuthentication(
                    TeamPrincipal.from(account),
                    claims.tenantId(),
                    claims.deptId(),
                    claims.jti(),
                    claims.expiresAt()));
            filterChain.doFilter(request, response);
        } catch (JwtException | IllegalArgumentException ex) {
            if (logout) {
                filterChain.doFilter(request, response);
                return;
            }
            errors.write(response, 401, ErrorCode.UNAUTHORIZED, "访问令牌无效", List.<ErrorDetail>of());
        } finally {
            SecurityContextHolder.clearContext();
            TenantContext.clear();
        }
    }

    private static boolean isLogout(HttpServletRequest request) {
        return "POST".equals(request.getMethod()) && "/api/v1/auth/logout".equals(request.getRequestURI());
    }
}
