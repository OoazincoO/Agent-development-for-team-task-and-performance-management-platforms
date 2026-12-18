package com.teamtask.common.crypto;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

public final class FieldCrypto {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final String HMAC_DOMAIN = "teamtask-email-hmac-v1";

    private final byte[] aesKey;
    private final byte[] hmacKey;
    private final SecureRandom random = new SecureRandom();

    public FieldCrypto(byte[] masterKey) {
        if (masterKey == null || masterKey.length != 32) {
            throw new IllegalArgumentException("data key must be 32 bytes");
        }
        this.aesKey = masterKey.clone();
        this.hmacKey = hmac(masterKey, HMAC_DOMAIN.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public byte[] encrypt(String plaintext) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] body = cipher.doFinal(plaintext.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + body.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(body, 0, out, iv.length, body.length);
            return out;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("encrypt failed", ex);
        }
    }

    public String decrypt(byte[] payload) {
        if (payload == null || payload.length <= IV_LENGTH) {
            throw new IllegalArgumentException("ciphertext too short");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(payload, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(payload, IV_LENGTH, payload.length - IV_LENGTH);
            return new String(plain, java.nio.charset.StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("decrypt failed", ex);
        }
    }

    public byte[] hmac(String normalized) {
        return hmac(hmacKey, normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public static FieldCrypto load(String base64, Path path, boolean generateIfMissing) {
        if (base64 != null && !base64.isBlank()) {
            byte[] key = Base64.getDecoder().decode(base64.trim());
            return new FieldCrypto(key);
        }
        try {
            if (Files.exists(path)) {
                byte[] key = Files.readAllBytes(path);
                return new FieldCrypto(key);
            }
            if (!generateIfMissing) {
                throw new IllegalStateException("missing data encryption key at " + path);
            }
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            Files.createDirectories(path.getParent() == null ? Path.of(".") : path.getParent());
            Files.write(path, key);
            path.toFile().setReadable(false, false);
            path.toFile().setReadable(true, true);
            path.toFile().setWritable(false, false);
            path.toFile().setWritable(true, true);
            return new FieldCrypto(key);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("failed to load data encryption key", ex);
        }
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("hmac failed", ex);
        }
    }
}
