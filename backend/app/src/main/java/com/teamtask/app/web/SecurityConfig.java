package com.teamtask.app.web;

import com.teamtask.app.config.AppProperties;
import com.teamtask.auth.RefreshProperties;
import com.teamtask.common.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

import java.util.List;

@Configuration
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AppProperties properties,
            RefreshProperties refreshProperties,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            IdentityHeaderFilter identityHeaderFilter,
            ApiErrorWriter errors) throws Exception {
        if (!refreshProperties.isCookieSecure()) {
            log.warn("refresh cookie Secure flag is off; do not use this outside local HTTP");
        }
        http.csrf(AbstractHttpConfigurer::disable)
                .anonymous(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(Customizer.withDefaults())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, ex) ->
                                errors.write(response, 401, ErrorCode.UNAUTHORIZED, "未登录", List.of()))
                        .accessDeniedHandler((request, response, ex) ->
                                errors.write(response, 403, ErrorCode.FORBIDDEN, "没有权限", List.of())))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout",
                            "/api/v1/auth/token-exchange").permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/api/v1/auth/captcha").permitAll();
                    auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
                    if (properties.getOpenapi().isPublic()) {
                        auth.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
                    }
                    auth.anyRequest().authenticated();
                })
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(identityHeaderFilter, JwtAuthenticationFilter.class);
        if (!refreshProperties.isCookieSecure()) {
            http.headers(headers -> headers.httpStrictTransportSecurity(hsts -> hsts.disable()));
        }
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(AppProperties properties, Environment environment) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(CorsPolicy.allowedOrigins(environment, properties));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of(
                "Authorization", "Content-Type", "Idempotency-Key", "X-CSRF-Token",
                "X-Tenant-Id", "X-Dept-Id", "X-Trace-Id", "traceparent"));
        configuration.setExposedHeaders(List.of("X-Trace-Id", "X-Idempotent-Replay"));
        configuration.setAllowCredentials(true);
        return request -> configuration;
    }

    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtRegistration(JwtAuthenticationFilter filter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<IdentityHeaderFilter> identityRegistration(IdentityHeaderFilter filter) {
        FilterRegistrationBean<IdentityHeaderFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
