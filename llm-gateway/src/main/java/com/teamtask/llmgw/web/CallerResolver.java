package com.teamtask.llmgw.web;

import com.teamtask.llmgw.config.GatewayProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
public class CallerResolver {

    public static final String REQUEST_ID = "llmgw.requestId";

    private final GatewayProperties properties;

    public CallerResolver(GatewayProperties properties) {
        this.properties = properties;
    }

    public Caller resolve(HttpServletRequest request, String feature) {
        if (!"dev".equalsIgnoreCase(properties.getAuthMode())) {
            throw new GatewayException(501, "AUTH_NOT_CONFIGURED", "生产令牌校验尚未启用");
        }
        String requestId = String.valueOf(request.getAttribute(REQUEST_ID));
        ParsedToken token = parse(request.getHeader("Authorization"));
        boolean mismatch = token != null && headerMismatch(request.getHeader("X-Tenant-Id"), token.tenantId)
                || token != null && headerMismatch(request.getHeader("X-Dept-Id"), token.deptId);
        boolean triggerForbidden = token != null && !token.service && ("SCHEDULE".equals(token.trigger) || "EVENT".equals(token.trigger));
        long tenantId = token != null ? token.tenantId : parseLong(request.getHeader("X-Tenant-Id"), 1L);
        Long deptId = token != null ? token.deptId : parseNullable(request.getHeader("X-Dept-Id"));
        Long userId = token != null ? token.userId : 1L;
        String trigger = token != null ? token.trigger : "USER";
        String[] prompt = splitPrompt(request.getHeader("X-Prompt-Version"));
        String[] trace = splitTrace(request.getHeader("traceparent"));
        return new Caller(requestId, tenantId, deptId, userId, trigger, mismatch, triggerForbidden, trace[0], trace[1],
                prompt[0], prompt[1], request.getHeader("X-User-Action"), request.getHeader("X-Sensitivity"), feature);
    }

    public void requirePlatformAdmin(HttpServletRequest request) {
        if (!"dev".equalsIgnoreCase(properties.getAuthMode())) {
            throw new GatewayException(501, "AUTH_NOT_CONFIGURED", "生产令牌校验尚未启用");
        }
        if (!"PLATFORM_ADMIN".equals(request.getHeader("X-Actor-Role"))) {
            throw new GatewayException(403, "ADMIN_FORBIDDEN", "只有 PLATFORM_ADMIN 可以修改模型设置");
        }
    }

    public long requireActorUserId(HttpServletRequest request) {
        return requireActor(request).userId;
    }

    public long requireActorTenantId(HttpServletRequest request) {
        return requireActor(request).tenantId;
    }

    private ParsedToken requireActor(HttpServletRequest request) {
        ParsedToken token = parse(request.getHeader("Authorization"));
        if (token == null) {
            throw new GatewayException(401, "UNAUTHORIZED", "凭证变更必须携带已认证操作者");
        }
        return token;
    }

    private ParsedToken parse(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        boolean service = authorization.startsWith("Bearer dev-service:");
        String prefix = service ? "Bearer dev-service:" : "Bearer dev:";
        if (!authorization.startsWith(prefix)) {
            throw new GatewayException(401, "UNAUTHORIZED", "无法识别的令牌");
        }
        String[] parts = authorization.substring(prefix.length()).split(":", -1);
        if (parts.length != 4) {
            throw new GatewayException(401, "UNAUTHORIZED", "无法识别的令牌");
        }
        try {
            long tenant = Long.parseLong(parts[0]);
            Long dept = "-".equals(parts[1]) || parts[1].isBlank() ? null : Long.parseLong(parts[1]);
            long user = Long.parseLong(parts[2]);
            return new ParsedToken(tenant, dept, user, parts[3], service);
        } catch (NumberFormatException ex) {
            throw new GatewayException(401, "UNAUTHORIZED", "无法识别的令牌");
        }
    }

    private static boolean headerMismatch(String header, Long tokenValue) {
        if (header == null || header.isBlank()) {
            return false;
        }
        if (tokenValue == null) {
            return true;
        }
        return !header.equals(String.valueOf(tokenValue));
    }

    private static long parseLong(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw new GatewayException(400, "BAD_REQUEST", "租户或部门头不是数字");
        }
    }

    private static Long parseNullable(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return parseLong(raw, 0);
    }

    private static String[] splitPrompt(String header) {
        if (header == null || header.isBlank() || !header.contains("@")) {
            return new String[]{null, null};
        }
        int at = header.lastIndexOf('@');
        return new String[]{header.substring(0, at), header.substring(at + 1)};
    }

    public static String traceId(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        return splitTrace(request.getHeader("traceparent"))[0];
    }

    private static String[] splitTrace(String header) {
        if (header == null || header.isBlank()) {
            return new String[]{null, null};
        }
        String[] parts = header.split("-");
        if (parts.length < 4) {
            return new String[]{null, null};
        }
        return new String[]{parts[1], parts[2]};
    }

    private record ParsedToken(long tenantId, Long deptId, long userId, String trigger, boolean service) {
    }
}