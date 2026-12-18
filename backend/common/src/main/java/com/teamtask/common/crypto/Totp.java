package com.teamtask.common.crypto;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;

public final class Totp {

    private static final int DIGITS = 6;
    private static final int STEP_SECONDS = 30;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private Totp() {
    }

    public static String randomSecret() {
        byte[] raw = new byte[20];
        new SecureRandom().nextBytes(raw);
        return base32(raw);
    }

    public static Long matchingStep(String base32Secret, String code, Instant now) {
        if (base32Secret == null || code == null || !code.matches("\\d{6}")) {
            return null;
        }
        byte[] key = decodeBase32(base32Secret);
        long counter = now.getEpochSecond() / STEP_SECONDS;
        for (long drift = -1; drift <= 1; drift++) {
            if (constantTimeEquals(code, format(code(key, counter + drift)))) {
                return counter + drift;
            }
        }
        return null;
    }

    public static boolean verify(String base32Secret, String code, Instant now) {
        if (base32Secret == null || code == null || !code.matches("\\d{6}")) {
            return false;
        }
        byte[] key = decodeBase32(base32Secret);
        long counter = now.getEpochSecond() / STEP_SECONDS;
        for (long drift = -1; drift <= 1; drift++) {
            if (constantTimeEquals(code, format(code(key, counter + drift)))) {
                return true;
            }
        }
        return false;
    }

    public static int code(byte[] key, long counter) {
        try {
            byte[] msg = ByteBuffer.allocate(8).putLong(counter).array();
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(msg);
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24)
                    | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8)
                    | (hash[offset + 3] & 0xff);
            return binary % 1_000_000;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("totp failed", ex);
        }
    }

    public static String base32(byte[] data) {
        StringBuilder out = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte value : data) {
            buffer = (buffer << 8) | (value & 0xff);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                out.append(ALPHABET.charAt((buffer >> bits) & 0x1f));
            }
        }
        if (bits > 0) {
            out.append(ALPHABET.charAt((buffer << (5 - bits)) & 0x1f));
        }
        return out.toString();
    }

    public static byte[] decodeBase32(String secret) {
        String normalized = secret.trim().replace("=", "").replace(" ", "").toUpperCase();
        int buffer = 0;
        int bits = 0;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < normalized.length(); i++) {
            int value = ALPHABET.indexOf(normalized.charAt(i));
            if (value < 0) {
                throw new IllegalArgumentException("invalid base32");
            }
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xff);
            }
        }
        return out.toByteArray();
    }

    private static String format(int code) {
        return "%06d".formatted(code);
    }

    private static boolean constantTimeEquals(String left, String right) {
        byte[] a = left.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] b = right.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return java.security.MessageDigest.isEqual(a, b);
    }
}
