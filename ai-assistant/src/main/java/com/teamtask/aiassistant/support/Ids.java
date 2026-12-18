package com.teamtask.aiassistant.support;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

public final class Ids {

    private static final long EPOCH = 1704067200000L;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static long last = -1L;
    private static long seq;

    private Ids() {
    }

    public static synchronized long snowflake() {
        long now = System.currentTimeMillis();
        if (now == last) {
            seq = (seq + 1) & 0xFFF;
            if (seq == 0) {
                while (now <= last) {
                    now = System.currentTimeMillis();
                }
            }
        } else {
            seq = 0;
        }
        last = now;
        return ((now - EPOCH) << 22) | (1L << 12) | seq;
    }

    public static String traceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String spanId() {
        byte[] buf = new byte[8];
        RANDOM.nextBytes(buf);
        return HexFormat.of().formatHex(buf);
    }

    public static String ulid() {
        char[] alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
        char[] out = new char[26];
        long time = System.currentTimeMillis();
        for (int i = 9; i >= 0; i--) {
            out[i] = alphabet[(int) (time & 31)];
            time >>>= 5;
        }
        byte[] rand = new byte[16];
        RANDOM.nextBytes(rand);
        for (int i = 10; i < 26; i++) {
            out[i] = alphabet[(rand[i - 10] & 0xFF) & 31];
        }
        return new String(out);
    }
}
