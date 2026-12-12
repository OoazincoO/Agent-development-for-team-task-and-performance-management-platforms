package com.teamtask.aiassistant.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

@Component
@Conditional(LocalOrTestOnly.class)
@ConditionalOnProperty(name = "ai.business.mode", havingValue = "mock", matchIfMissing = true)
public class MockTokenExchange implements OboTokenProvider {

    private final ObjectMapper mapper;
    private final Clock clock;
    private final AtomicReference<Set<String>> lastScopes = new AtomicReference<>(Set.of());

    public MockTokenExchange(ObjectMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public DelegationToken exchange(UserPrincipal user, String subjectToken, Set<String> scopes, String traceId, Duration ttl) {
        lastScopes.set(Set.copyOf(scopes));
        ObjectNode body = mapper.createObjectNode();
        body.put("sub", user.userId());
        body.put("tid", user.tenantId());
        body.put("act", "ai-assistant");
        body.put("trace_id", traceId);
        body.put("exp", clock.instant().plus(ttl).getEpochSecond());
        body.putPOJO("scope", scopes);
        String raw;
        try {
            raw = "mock-obo." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mapper.writeValueAsString(body).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return new DelegationToken(user.tenantId(), user.userId(), traceId, Set.copyOf(scopes), clock.instant().plus(ttl), raw);
    }

    public Set<String> lastScopes() {
        return lastScopes.get();
    }
}
