package com.teamtask.aiassistant.audit;

public record AuditEvent(
        long tenantId,
        long id,
        String action,
        String result,
        long actorUserId,
        String resourceId,
        String traceId,
        String requestId,
        Long confirmedBy,
        String dataScope,
        String detailJson
) {
}
