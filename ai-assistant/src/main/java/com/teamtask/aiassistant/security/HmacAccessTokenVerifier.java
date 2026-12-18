package com.teamtask.aiassistant.security;

import com.teamtask.aiassistant.config.AiProperties;
import java.time.Instant;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

@Component
@Conditional(LocalOrTestOnly.class)
public class HmacAccessTokenVerifier implements AccessTokenVerifier {

    private final HmacTokens tokens;
    private final AiProperties properties;

    public HmacAccessTokenVerifier(HmacTokens tokens, AiProperties properties) {
        this.tokens = tokens;
        this.properties = properties;
    }

    @Override
    public UserPrincipal verify(String token, Instant now) {
        return tokens.verify(token, properties.getSecurity().getHmacSecret(), now);
    }
}
