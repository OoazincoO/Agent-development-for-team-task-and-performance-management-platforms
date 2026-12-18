package com.teamtask.aiassistant.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.config.Profiles;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.support.Ids;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class AuthFilter extends OncePerRequestFilter {

    public static final String PRINCIPAL = "ai.principal";
    public static final String TRACE_ID = "ai.traceId";
    public static final String SUBJECT_TOKEN = "ai.subjectToken";
    public static final String REQUEST_ID = "ai.requestId";

    private final AccessTokenVerifier tokens;
    private final RevocationGuard revocation;
    private final ScopeVersionGuard scopeVersions;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Environment environment;

    public AuthFilter(AccessTokenVerifier tokens, RevocationGuard revocation, ScopeVersionGuard scopeVersions,
                      ObjectMapper mapper, Clock clock, Environment environment) {
        this.tokens = tokens;
        this.revocation = revocation;
        this.scopeVersions = scopeVersions;
        this.mapper = mapper;
        this.clock = clock;
        this.environment = environment;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/actuator") || "OPTIONS".equalsIgnoreCase(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws java.io.IOException, jakarta.servlet.ServletException {
        String traceId = resolveTraceId(request);
        request.setAttribute(TRACE_ID, traceId);
        request.setAttribute(REQUEST_ID, requestId(request, traceId));
        response.setHeader("X-Trace-Id", traceId);
        response.setHeader("X-Request-Id", request.getAttribute(REQUEST_ID).toString());
        if (!request.getRequestURI().startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }
        try {
            String header = request.getHeader("Authorization");
            if (header == null || !header.startsWith("Bearer ")) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
            }
            String subjectToken = header.substring(7).trim();
            UserPrincipal user = tokens.verify(subjectToken, clock.instant());
            revocation.enforce(user, requestId(request));
            user = scopeVersions.enforce(user, requestId(request), Profiles.localOrTestOnly(environment));
            request.setAttribute(SUBJECT_TOKEN, subjectToken);
            rejectMismatch("X-Tenant-Id", request, user.tenantId());
            rejectMismatch("X-Dept-Id", request, user.deptId());
            request.setAttribute(PRINCIPAL, user);
            chain.doFilter(request, response);
        } catch (AiException ex) {
            response.setStatus(ex.code().httpStatus());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            mapper.writeValue(response.getWriter(), ex.body(traceId));
        }
    }

    public static UserPrincipal principal(HttpServletRequest request) {
        Object value = request.getAttribute(PRINCIPAL);
        if (value instanceof UserPrincipal user) {
            return user;
        }
        throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
    }

    public static String traceId(HttpServletRequest request) {
        Object value = request.getAttribute(TRACE_ID);
        return value == null ? Ids.traceId() : value.toString();
    }

    public static String subjectToken(HttpServletRequest request) {
        Object value = request.getAttribute(SUBJECT_TOKEN);
        return value == null ? "" : value.toString();
    }

    public static String requestId(HttpServletRequest request) {
        Object value = request.getAttribute(REQUEST_ID);
        return value == null ? traceId(request) : value.toString();
    }

    private static String requestId(HttpServletRequest request, String traceId) {
        String incoming = request.getHeader("X-Request-Id");
        if (incoming != null && incoming.matches("[A-Za-z0-9._-]{1,64}")) {
            return incoming;
        }
        return traceId;
    }

    private static void rejectMismatch(String header, HttpServletRequest request, long expected) {
        String raw = request.getHeader(header);
        if (raw == null || raw.isBlank()) {
            return;
        }
        try {
            if (Long.parseLong(raw.trim()) != expected) {
                throw new AiException(AiErrorCode.IDENTITY_MISMATCH, "请求头与登录身份不一致");
            }
        } catch (NumberFormatException ex) {
            throw new AiException(AiErrorCode.IDENTITY_MISMATCH, "请求头与登录身份不一致");
        }
    }

    private static String resolveTraceId(HttpServletRequest request) {
        String incoming = request.getHeader("X-Trace-Id");
        if (incoming != null && incoming.matches("[0-9a-fA-F]{32}")) {
            return incoming.toLowerCase();
        }
        String parent = request.getHeader("traceparent");
        if (parent != null) {
            String[] parts = parent.split("-");
            if (parts.length >= 3 && parts[1].matches("[0-9a-fA-F]{32}")) {
                return parts[1].toLowerCase();
            }
        }
        return Ids.traceId();
    }
}
