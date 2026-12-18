package com.teamtask.common.crypto;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TotpTest {

    @Test
    void matchesRfc6238Sha1Vector() {
        byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertEquals(287082, Totp.code(secret, 59 / 30));
    }

    @Test
    void verifiesCurrentWindow() {
        String secret = Totp.randomSecret();
        int code = Totp.code(Totp.decodeBase32(secret), Instant.parse("2026-11-30T00:00:00Z").getEpochSecond() / 30);
        assertTrue(Totp.verify(secret, "%06d".formatted(code), Instant.parse("2026-11-30T00:00:00Z")));
    }
}
