package com.teamtask.aiassistant.trace;

import com.teamtask.aiassistant.security.UserPrincipal;
import java.math.BigDecimal;
import java.time.Instant;

public interface AiTraceSink {

    void save(UserPrincipal user, String traceId, String feature, TraceSession session, Instant started, Instant ended);

    void updateOutcome(long tenantId, String traceId, String outcome, BigDecimal editRatio);
}
