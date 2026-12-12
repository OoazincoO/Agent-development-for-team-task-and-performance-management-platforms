package com.teamtask.llmgw.config;

import java.security.SecureRandom;

public final class Ulids {

    private static final char[] CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private Ulids() {
    }

    public static String next() {
        byte[] random = new byte[10];
        RANDOM.nextBytes(random);
        return encodeTime(System.currentTimeMillis()) + encodeRandom(random);
    }

    static String encodeTime(long time) {
        char[] chars = new char[10];
        for (int i = chars.length - 1; i >= 0; i--) {
            chars[i] = CROCKFORD[(int) (time & 31)];
            time >>>= 5;
        }
        return new String(chars);
    }

    static String encodeRandom(byte[] random) {
        char[] out = new char[16];
        int buffer = 0;
        int bits = 0;
        int index = 0;
        for (byte value : random) {
            buffer = (buffer << 8) | (value & 0xFF);
            bits += 8;
            while (bits >= 5 && index < out.length) {
                bits -= 5;
                out[index++] = CROCKFORD[(buffer >> bits) & 31];
            }
        }
        return new String(out);
    }
}
