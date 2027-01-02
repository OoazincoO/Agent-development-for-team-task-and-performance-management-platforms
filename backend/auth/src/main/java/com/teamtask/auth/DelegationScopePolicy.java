package com.teamtask.auth;

import java.util.Set;
import java.util.regex.Pattern;

public final class DelegationScopePolicy {

    private static final Pattern TASK_ID = Pattern.compile("^/api/v1/tasks/[0-9]+$");
    private static final Pattern SUBTASKS_BATCH = Pattern.compile("^/api/v1/tasks/[0-9]+/subtasks:batch$");
    private static final Pattern REPORT_DRAFT = Pattern.compile("^/api/v1/reports/\\d{4}-\\d{2}-\\d{2}/draft$");

    private DelegationScopePolicy() {
    }

    public static boolean allowed(String method, String path, Set<String> scopes) {
        if (method == null || path == null || scopes == null || scopes.isEmpty()) {
            return false;
        }
        String verb = method.toUpperCase();
        if ("GET".equals(verb) && ("/api/v1/tasks".equals(path) || TASK_ID.matcher(path).matches())) {
            return scopes.contains("task:read") && !hasWrite(scopes);
        }
        if ("GET".equals(verb) && "/api/v1/me/day-activity".equals(path)) {
            return scopes.contains("report:read") && !hasWrite(scopes);
        }
        if ("POST".equals(verb) && (SUBTASKS_BATCH.matcher(path).matches() || "/api/v1/tasks:batch-close".equals(path))) {
            return scopes.equals(Set.of("task:write"));
        }
        if ("PUT".equals(verb) && REPORT_DRAFT.matcher(path).matches()) {
            return scopes.equals(Set.of("report:write"));
        }
        return false;
    }

    private static boolean hasWrite(Set<String> scopes) {
        return scopes.contains("task:write") || scopes.contains("report:write");
    }
}
