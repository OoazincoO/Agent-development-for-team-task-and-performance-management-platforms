package com.teamtask.app.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.teamtask.auth.AccessTokenClaims;
import com.teamtask.auth.DelegationJwtService;
import com.teamtask.auth.DelegationScopePolicy;
import com.teamtask.auth.DelegationTokenClaims;
import com.teamtask.auth.JwtService;
import com.teamtask.auth.RefreshTokenService;
import com.teamtask.auth.TeamAuthentication;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.error.ErrorDetail;
import com.teamtask.common.security.ActingAgent;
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
import java.time.Instant;
import java.util.List;
import java.util.Set;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwt;
    private final DelegationJwtService delegation;
    private final RefreshTokenService sessions;
    private final ActiveAccountLoader accounts;
    private final ApiErrorWriter errors;

    public JwtAuthenticationFilter(
            JwtService jwt,
            DelegationJwtService delegation,
            RefreshTokenService sessions,
            ActiveAccountLoader accounts,
            ApiErrorWriter errors) {
        this.jwt = jwt;
        this.delegation = delegation;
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
            if (delegationToken(token)) {
                if (!authenticateDelegation(token, request, response, logout)) {
                    return;
                }
            } else if (!authenticateUser(token, response, logout)) {
                return;
            }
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
            ActingAgent.clear();
        }
    }

    private boolean authenticateUser(String token, HttpServletResponse response, boolean logout) throws IOException {
        AccessTokenClaims claims = jwt.parse(token);
        if (!acceptSession(claims.jti(), claims.tenantId(), claims.userId(), claims.scopeVer(), claims.deptId(),
                claims.expiresAt(), null, null, Set.of(), response, logout)) {
            return false;
        }
        return true;
    }

    private boolean authenticateDelegation(
            String token,
            HttpServletRequest request,
            HttpServletResponse response,
            boolean logout) throws IOException {
        DelegationTokenClaims claims = delegation.parse(token);
        if (!acceptSession(claims.jti(), claims.tenantId(), claims.userId(), claims.scopeVer(), claims.deptId(),
                claims.expiresAt(), claims.actor(), claims.traceId(), claims.scopes(), response, logout)) {
            return false;
        }
        if (!DelegationScopePolicy.allowed(request.getMethod(), request.getRequestURI(), claims.scopes())) {
            errors.write(response, 403, ErrorCode.FORBIDDEN_SCOPE, "委托令牌无权访问该接口", List.of());
            return false;
        }
        return true;
    }

    private boolean acceptSession(
            String jti,
            long tenantId,
            long userId,
            int scopeVer,
            long deptId,
            Instant expiresAt,
            String actor,
            String traceId,
            Set<String> scopes,
            HttpServletResponse response,
            boolean logout) throws IOException {
        if (sessions.accessTokenRevoked(jti)) {
            if (logout) {
                return true;
            }
            errors.write(response, 401, ErrorCode.TOKEN_REVOKED, "登录已失效", List.of());
            return false;
        }
        TenantContext.set(tenantId);
        ActiveAccount account = accounts.load(tenantId, userId).orElse(null);
        if (account == null
                || account.status() != 1
                || account.scopeVer() != scopeVer
                || account.deptId() != deptId
                || account.tenantId() != tenantId) {
            if (logout) {
                TenantContext.clear();
                return true;
            }
            errors.write(response, 401, ErrorCode.TOKEN_REVOKED, "登录已失效", List.of());
            return false;
        }
        SecurityContextHolder.getContext().setAuthentication(new TeamAuthentication(
                TeamPrincipal.from(account),
                tenantId,
                deptId,
                jti,
                expiresAt,
                actor,
                traceId,
                scopes));
        ActingAgent.set(actor);
        return true;
    }

    private static boolean delegationToken(String token) {
        JsonNode payload = JwtService.peekPayload(token);
        return payload.hasNonNull("act");
    }

    private static boolean isLogout(HttpServletRequest request) {
        return "POST".equals(request.getMethod()) && "/api/v1/auth/logout".equals(request.getRequestURI());
    }
}
