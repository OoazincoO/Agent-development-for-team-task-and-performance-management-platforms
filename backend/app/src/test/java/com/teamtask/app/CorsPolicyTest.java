package com.teamtask.app;

import com.teamtask.app.config.AppProperties;
import com.teamtask.app.web.CorsPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class CorsPolicyTest {

    @Test
    void localProfileAllowsLoopbackViteOrigins() {
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("local");
        AppProperties properties = new AppProperties();
        properties.getCors().setAllowedOrigins("https://app.example");
        assertThat(CorsPolicy.allowedOrigins(local, properties))
                .containsExactly("http://127.0.0.1:5173", "http://localhost:5173");
    }

    @Test
    void nonLocalProfilesKeepConfiguredOriginsAndDoNotAddLoopbackIp() {
        AppProperties properties = new AppProperties();
        MockEnvironment test = new MockEnvironment();
        test.setActiveProfiles("test");
        assertThat(CorsPolicy.allowedOrigins(test, properties)).containsExactly("http://localhost:5173");
        assertThat(CorsPolicy.allowedOrigins(test, properties)).doesNotContain("http://127.0.0.1:5173");

        MockEnvironment prodLocal = new MockEnvironment();
        prodLocal.setActiveProfiles("prod", "local");
        properties.getCors().setAllowedOrigins("https://app.example");
        assertThat(CorsPolicy.allowedOrigins(prodLocal, properties)).containsExactly("https://app.example");
    }

    @Test
    void localYamlListsBothViteOriginsAndDefaultYamlDoesNotWiden() throws Exception {
        String local = new String(
                getClass().getClassLoader().getResourceAsStream("application-local.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        String defaults = new String(
                getClass().getClassLoader().getResourceAsStream("application.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(local).contains("http://127.0.0.1:5173");
        assertThat(local).contains("http://localhost:5173");
        assertThat(defaults).contains("http://localhost:5173");
        assertThat(defaults).doesNotContain("http://127.0.0.1:5173");
    }
}
