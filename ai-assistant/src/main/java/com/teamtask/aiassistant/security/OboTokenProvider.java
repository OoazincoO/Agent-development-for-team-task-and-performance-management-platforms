package com.teamtask.aiassistant.security;

import java.time.Duration;
import java.util.Set;

public interface OboTokenProvider {

    DelegationToken exchange(UserPrincipal user, String subjectToken, Set<String> scopes, String traceId, Duration ttl);
}
