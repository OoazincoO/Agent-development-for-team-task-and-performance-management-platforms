package com.teamtask.llmgw.crypto;

import com.teamtask.llmgw.web.GatewayException;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;
import java.util.Arrays;

@Component
public final class EnvelopeCipher {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int DEK_LENGTH = 32;
    private final SecureRandom random = new SecureRandom();

    public EncryptedSecret encrypt(byte[] masterKey, String masterKeyId, String plaintext) {
        byte[] dek = new byte[DEK_LENGTH];
        random.nextBytes(dek);
        try {
            byte[] keyIv = randomBytes(IV_LENGTH);
            byte[] keyCiphertext = aesGcm(dek, keyIv, masterKeyId, plaintext.getBytes(java.nio.charset.StandardCharsets.UTF_8), true);
            byte[] dekIv = randomBytes(IV_LENGTH);
            byte[] dekBody = aesGcm(masterKey, dekIv, masterKeyId, dek, true);
            byte[] dekCiphertext = new byte[dekIv.length + dekBody.length];
            System.arraycopy(dekIv, 0, dekCiphertext, 0, dekIv.length);
            System.arraycopy(dekBody, 0, dekCiphertext, dekIv.length, dekBody.length);
            return new EncryptedSecret(keyCiphertext, keyIv, dekCiphertext, masterKeyId, last4(plaintext));
        } finally {
            Arrays.fill(dek, (byte) 0);
        }
    }

    public String decrypt(byte[] masterKey, String masterKeyId, byte[] keyCiphertext, byte[] keyIv, byte[] dekCiphertext) {
        if (keyCiphertext == null || keyIv == null || dekCiphertext == null || dekCiphertext.length <= IV_LENGTH) {
            throw new GatewayException(500, "CREDENTIAL_DECRYPT_FAILED", "凭证密文不完整");
        }
        byte[] dekIv = Arrays.copyOfRange(dekCiphertext, 0, IV_LENGTH);
        byte[] dekBody = Arrays.copyOfRange(dekCiphertext, IV_LENGTH, dekCiphertext.length);
        byte[] dek = aesGcm(masterKey, dekIv, masterKeyId, dekBody, false);
        try {
            byte[] plain = aesGcm(dek, keyIv, masterKeyId, keyCiphertext, false);
            return new String(plain, java.nio.charset.StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(dek, (byte) 0);
        }
    }

    private byte[] aesGcm(byte[] key, byte[] iv, String aad, byte[] payload, boolean encrypt) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKey secretKey = new SecretKeySpec(key, "AES");
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return cipher.doFinal(payload);
        } catch (Exception ex) {
            throw new GatewayException(500, "CREDENTIAL_DECRYPT_FAILED", "凭证加解密失败");
        }
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    public static String last4(String plaintext) {
        if (plaintext == null || plaintext.length() < 8) {
            throw new GatewayException(400, "CREDENTIAL_REJECTED", "API Key 过短");
        }
        return plaintext.substring(plaintext.length() - 4);
    }

    public static String mask(String last4) {
        return "****" + last4;
    }
}
