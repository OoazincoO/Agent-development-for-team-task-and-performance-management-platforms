package com.teamtask.auth;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({JwtProperties.class, RefreshProperties.class, LoginSecurityProperties.class})
public class AuthConfiguration {

    @org.springframework.context.annotation.Bean
    public JwtKeyMaterial jwtKeyMaterial(JwtProperties properties) {
        return JwtKeyMaterial.load(properties);
    }
}
