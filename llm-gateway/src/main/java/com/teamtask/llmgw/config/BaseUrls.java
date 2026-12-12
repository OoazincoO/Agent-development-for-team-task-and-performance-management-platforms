package com.teamtask.llmgw.config;

import com.teamtask.llmgw.web.GatewayException;

import java.net.URI;
import java.util.List;
import java.util.Locale;

public final class BaseUrls {

    private BaseUrls() {
    }

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            throw rejected("Base URL 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw rejected("Base URL 无法解析");
        }
        if (uri.getUserInfo() != null) {
            throw rejected("Base URL 不能包含用户信息");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw rejected("Base URL 必须是 https 地址");
        }
        String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
        if (uri.getQuery() != null || uri.getFragment() != null) {
            throw rejected("Base URL 不能带查询串或片段");
        }
        String port = uri.getPort() == -1 ? "" : ":" + uri.getPort();
        return "https://" + uri.getHost().toLowerCase(Locale.ROOT) + port + path;
    }

    public static void requireAllowed(String raw, List<String> allowlist) {
        String normalized = normalize(raw);
        for (String item : allowlist) {
            if (normalize(item).equals(normalized)) {
                return;
            }
        }
        throw rejected("Base URL 不在部署白名单中");
    }

    public static String chatCompletions(String baseUrl) {
        return normalize(baseUrl) + "/v1/chat/completions";
    }

    public static String models(String baseUrl) {
        return normalize(baseUrl) + "/v1/models";
    }

    private static GatewayException rejected(String message) {
        return new GatewayException(400, "BASE_URL_NOT_ALLOWED", message);
    }
}
