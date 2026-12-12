package com.teamtask.app;

import com.teamtask.auth.AuthCookies;
import org.junit.jupiter.api.Test;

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
}
