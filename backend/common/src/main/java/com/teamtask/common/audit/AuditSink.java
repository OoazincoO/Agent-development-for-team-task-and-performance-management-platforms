package com.teamtask.common.audit;

public interface AuditSink {

    void record(AuditRecord record);

    void recordInNewTransaction(AuditRecord record);
}
