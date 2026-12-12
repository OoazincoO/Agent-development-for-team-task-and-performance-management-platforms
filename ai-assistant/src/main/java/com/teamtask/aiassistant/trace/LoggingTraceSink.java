package com.teamtask.aiassistant.trace;

import com.teamtask.aiassistant.security.UserPrincipal;
import java.math.BigDecimal;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ai.trace.sink", havingValue = "log", matchIfMissing = true)
public class LoggingTraceSink implements AiTraceSink {

    private static final Logger log = LoggerFactory.getLogger(LoggingTraceSink.class);

    @Override
    public void save(UserPrincipal user, String traceId, String feature, TraceSession session, Instant started, Instant ended) {
        log.info("trace feature={} trace_id={} status={} prompt_version={}",
                feature, traceId, session.status(), session.promptVersion());
    }

    @Override
    public void updateOutcome(long tenantId, String traceId, String outcome, BigDecimal editRatio) {
        log.info("trace outcome trace_id={} outcome={}", traceId, outcome);
    }
}
