package com.teamtask.app.web;

import com.teamtask.auth.TeamAuthentication;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.web.IdentityHeaders;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

@Component
public class IdentityHeaderFilter extends OncePerRequestFilter {

    private final ApiErrorWriter errors;
    private final SecurityMetrics metrics;

    public IdentityHeaderFilter(ApiErrorWriter errors, SecurityMetrics metrics) {
        this.errors = errors;
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof TeamAuthentication authentication
                && (mismatched(request, IdentityHeaders.TENANT, authentication.tokenTenantId())
                || mismatched(request, IdentityHeaders.DEPT, authentication.tokenDeptId()))) {
            metrics.identityMismatch();
            errors.write(response, 400, ErrorCode.IDENTITY_MISMATCH, "租户或部门与登录身份不一致", List.of());
            return;
        }
        filterChain.doFilter(request, response);
    }

    private static boolean mismatched(HttpServletRequest request, String header, long expected) {
        List<String> values = Collections.list(request.getHeaders(header));
        if (values.isEmpty()) {
            return false;
        }
        if (values.size() != 1) {
            return true;
        }
        String value = values.getFirst();
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            return Long.parseLong(value.trim()) != expected;
        } catch (NumberFormatException ex) {
            return true;
        }
    }
}
