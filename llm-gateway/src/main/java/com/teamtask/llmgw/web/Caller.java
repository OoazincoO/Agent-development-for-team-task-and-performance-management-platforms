package com.teamtask.llmgw.web;

public record Caller(
        String requestId,
        long tenantId,
        Long deptId,
        Long userId,
        String trigger,
        boolean identityMismatch,
        boolean triggerForbidden,
        String traceId,
        String spanId,
        String promptId,
        String promptVersion,
        String userAction,
        String sensitivity,
        String feature
) {
    public Caller withFeature(String feature, long tenantId, Long deptId, Long userId, String traceId,
                              String promptId, String promptVersion, String userAction, String sensitivity, String trigger) {
        return new Caller(requestId, tenantId, deptId, userId, trigger, false, false, traceId, spanId,
                promptId, promptVersion, userAction, sensitivity, feature);
    }
}