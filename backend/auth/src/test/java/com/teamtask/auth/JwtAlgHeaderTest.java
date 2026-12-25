package com.teamtask.auth;

import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtAlgHeaderTest {

    @Test
    void acceptsRs256JsonHeader() {
        assertThatCode(() -> JwtService.requireRs256(token("{\"alg\":\"RS256\",\"typ\":\"JWT\"}")))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsNoneHs256MissingAndNonStringAlg() {
        assertRejected("{\"alg\":\"none\"}");
        assertRejected("{\"alg\":\"HS256\"}");
        assertRejected("{\"alg\":\"RS384\"}");
        assertRejected("{\"typ\":\"JWT\"}");
        assertRejected("{\"alg\":256}");
        assertRejected("{\"alg\":true}");
        assertRejected("{\"alg\":[\"RS256\"]}");
        assertRejected("{\"alg\":{\"name\":\"RS256\"}}");
        assertRejected("{\"alg\":null}");
    }

    @Test
    void rejectsMalformedHeaderAndRegexBypass() {
        assertThatThrownBy(() -> JwtService.requireRs256("not-a-jwt"))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> JwtService.requireRs256(raw("@@@") + ".e30.c2ln"))
                .isInstanceOf(JwtException.class);
        assertRejected("{alg:RS256}");
        assertRejected("[\"RS256\"]");
        assertRejected("\"RS256\"");
        assertRejected("{\"alg\":\"none\",\"note\":\"\\\"alg\\\":\\\"RS256\\\"\"}");
        assertRejected("{\"alg\":\"HS256\",\"alg\":\"RS256\"}");
        assertRejected("{\"ALG\":\"RS256\"}");
        assertRejected("{\"alg\":\"rs256\"}");
    }

    private static void assertRejected(String headerJson) {
        assertThatThrownBy(() -> JwtService.requireRs256(token(headerJson)))
                .isInstanceOf(JwtException.class);
    }

    private static String token(String headerJson) {
        return raw(headerJson) + ".e30.c2ln";
    }

    private static String raw(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
