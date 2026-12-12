package com.teamtask.app.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.TeamPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;

@Component
@Order(0)
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final ApiErrorWriter errors;

    public IdempotencyFilter(StringRedisTemplate redis, ObjectMapper objectMapper, ApiErrorWriter errors) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!WRITES.contains(request.getMethod()) || !request.getRequestURI().startsWith("/api/v1/")
                || request.getRequestURI().startsWith("/api/v1/auth/")) {
            filterChain.doFilter(request, response);
            return;
        }
        String key = request.getHeader("Idempotency-Key");
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,200}")) {
            errors.write(response, 400, ErrorCode.IDEMPOTENCY_KEY_REQUIRED, "写请求必须带合法的 Idempotency-Key", java.util.List.of());
            return;
        }
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof org.springframework.security.core.Authentication authentication)
                || !(authentication.getPrincipal() instanceof TeamPrincipal principal)) {
            filterChain.doFilter(request, response);
            return;
        }
        String redisKey = "tt:idem:" + sha256(principal.tenantId() + "|" + principal.userId() + "|"
                + request.getMethod() + "|" + request.getRequestURI() + "|" + nullToEmpty(request.getQueryString()) + "|" + key);
        String cached = redis.opsForValue().get(redisKey);
        if (cached != null) {
            CachedResponse stored = objectMapper.readValue(cached, CachedResponse.class);
            response.setStatus(stored.status());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setHeader("X-Idempotent-Replay", "true");
            response.getWriter().write(stored.body());
            return;
        }
        String lockKey = redisKey + ":lock";
        Boolean locked = redis.opsForValue().setIfAbsent(lockKey, "1", Duration.ofMinutes(2));
        if (!Boolean.TRUE.equals(locked)) {
            errors.write(response, 409, ErrorCode.IDEMPOTENCY_IN_PROGRESS, "相同幂等键的请求正在处理", java.util.List.of());
            return;
        }
        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            filterChain.doFilter(request, wrapper);
            byte[] body = wrapper.getContentAsByteArray();
            if (wrapper.getStatus() < 500) {
                redis.opsForValue().set(redisKey, objectMapper.writeValueAsString(
                        new CachedResponse(wrapper.getStatus(), new String(body, StandardCharsets.UTF_8))), Duration.ofHours(24));
            }
        } finally {
            redis.delete(lockKey);
            wrapper.copyBodyToResponse();
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record CachedResponse(int status, String body) {
    }
}
