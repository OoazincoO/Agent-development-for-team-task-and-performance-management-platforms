package com.teamtask.app.web;

import com.teamtask.app.config.AppProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.util.List;

public final class CorsPolicy {

    public static final List<String> LOCAL_ORIGINS = List.of(
            "http://127.0.0.1:5173",
            "http://localhost:5173");

    private CorsPolicy() {
    }

    public static List<String> allowedOrigins(Environment environment, AppProperties properties) {
        if (environment.acceptsProfiles(Profiles.of("local"))
                && !environment.acceptsProfiles(Profiles.of("prod"))) {
            return LOCAL_ORIGINS;
        }
        return properties.getCors().origins();
    }
}
