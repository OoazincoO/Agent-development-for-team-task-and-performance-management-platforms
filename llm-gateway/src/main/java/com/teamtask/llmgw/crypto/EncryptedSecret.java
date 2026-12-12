package com.teamtask.llmgw.crypto;

public record EncryptedSecret(byte[] keyCiphertext, byte[] keyIv, byte[] dekCiphertext, String masterKeyId, String keyLast4) {

    @Override
    public String toString() {
        return "EncryptedSecret{masterKeyId=" + masterKeyId + ", keyLast4=" + keyLast4 + "}";
    }
}