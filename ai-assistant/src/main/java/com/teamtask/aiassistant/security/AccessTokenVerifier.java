package com.teamtask.aiassistant.security;

import java.time.Instant;

public interface AccessTokenVerifier {

    UserPrincipal verify(String token, Instant now);
}
