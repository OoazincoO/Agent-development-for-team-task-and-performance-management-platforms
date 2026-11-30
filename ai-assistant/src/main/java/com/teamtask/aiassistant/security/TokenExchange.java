package com.teamtask.aiassistant.security;

import java.time.Duration;
import java.util.Set;

public interface TokenExchange {

    DelegationToken exchange(UserPrincipal user, Set<String> scopes, String traceId, Duration ttl);
}
