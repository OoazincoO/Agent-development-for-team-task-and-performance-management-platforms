package com.teamtask.aiassistant.audit;

public interface AuditSink {

    void append(AuditEvent event);
}
