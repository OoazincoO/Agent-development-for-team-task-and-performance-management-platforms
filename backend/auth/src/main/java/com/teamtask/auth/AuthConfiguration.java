package com.teamtask.auth;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({JwtProperties.class, RefreshProperties.class, LoginSecurityProperties.class})
public class AuthConfiguration {

    @org.springframework.context.annotation.Bean
    @org.springframework.context.annotation.Primary
    public JwtKeyMaterial jwtKeyMaterial(JwtProperties properties) {
        return JwtKeyMaterial.load(properties);
    }

    @org.springframework.context.annotation.Bean
    public DelegationKeyMaterial delegationJwtKeyMaterial(JwtProperties properties) {
        return new DelegationKeyMaterial(JwtKeyMaterial.loadDelegation(properties));
    }
}
