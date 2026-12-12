package com.teamtask.app;

import com.teamtask.auth.AuthCookies;
import com.teamtask.auth.RefreshProperties;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class CsrfComparisonTest {

    @Test
    void comparesDoubleSubmitValuesInConstantTime() {
        assertThat(AuthCookies.matches("same-token", "same-token")).isTrue();
        assertThat(AuthCookies.matches("same-token", "same-tokEn")).isFalse();
        assertThat(AuthCookies.matches("short", "much-longer-value")).isFalse();
        assertThat(AuthCookies.matches(null, "value")).isFalse();
        assertThat(AuthCookies.matches("  ", "  ")).isFalse();
    }

    @Test
    void csrfCookiePathDefaultsToRootAndCookiesAreSecureOutsideLocal() throws Exception {
        RefreshProperties properties = new RefreshProperties();
        assertThat(properties.isCookieSecure()).isTrue();
        assertThat(properties.getCookiePath()).isEqualTo("/api/v1/auth");
        assertThat(properties.getCsrfCookiePath()).isEqualTo("/");
        properties.setCsrfCookiePath(" ");
        assertThat(properties.getCsrfCookiePath()).isEqualTo("/");

        String defaults = new String(
                getClass().getClassLoader().getResourceAsStream("application.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(defaults).contains("cookie-secure: true");
        assertThat(defaults).contains("csrf-cookie-path: /");
        assertThat(defaults).contains("password: ${APP_DB_PASSWORD:}");
        assertThat(defaults).doesNotContain("APP_DB_PASSWORD:local-demo-only");

        String local = new String(
                getClass().getClassLoader().getResourceAsStream("application-local.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(local).contains("cookie-secure: false");
        assertThat(local).contains("${APP_DB_PASSWORD:local-demo-only}");
    }
}
