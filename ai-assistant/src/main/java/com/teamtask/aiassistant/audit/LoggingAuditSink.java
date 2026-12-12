package com.teamtask.aiassistant.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ai.audit.sink", havingValue = "log", matchIfMissing = true)
public class LoggingAuditSink implements AuditSink {

    private static final Logger log = LoggerFactory.getLogger(LoggingAuditSink.class);

    @Override
    public void append(AuditEvent event) {
        log.info("audit action={} result={} request_id={} tenant_id={} resource_id={}",
                event.action(), event.result(), event.requestId(), event.tenantId(), event.resourceId());
    }
}
