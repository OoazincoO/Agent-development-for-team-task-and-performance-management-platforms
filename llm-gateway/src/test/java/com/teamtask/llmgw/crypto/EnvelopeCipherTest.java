package com.teamtask.llmgw.crypto;

import com.teamtask.llmgw.web.GatewayException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvelopeCipherTest {

    private final EnvelopeCipher cipher = new EnvelopeCipher();
    private final byte[] master = MasterKeys.decode("ERERERERERERERERERERERERERERERERERERERERERE=");

    @Test
    void roundTripsAndDoesNotStorePlaintext() {
        String key = "sk-test-not-a-real-key-abcd";
        EncryptedSecret first = cipher.encrypt(master, "test", key);
        EncryptedSecret second = cipher.encrypt(master, "test", key);
        assertThat(first.keyLast4()).isEqualTo("abcd");
        assertThat(first.keyCiphertext()).isNotEqualTo(key.getBytes());
        assertThat(first.keyCiphertext()).isNotEqualTo(second.keyCiphertext());
        assertThat(new String(first.keyCiphertext())).doesNotContain(key);
        assertThat(cipher.decrypt(master, "test", first.keyCiphertext(), first.keyIv(), first.dekCiphertext())).isEqualTo(key);
    }

    @Test
    void rejectsTamperedCiphertextAndWrongMasterKey() {
        EncryptedSecret secret = cipher.encrypt(master, "test", "sk-test-not-a-real-key-abcd");
        byte[] tampered = Arrays.copyOf(secret.keyCiphertext(), secret.keyCiphertext().length);
        tampered[0] ^= 0x01;
        assertThatThrownBy(() -> cipher.decrypt(master, "test", tampered, secret.keyIv(), secret.dekCiphertext()))
                .isInstanceOf(GatewayException.class);
        byte[] other = MasterKeys.decode("IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI=");
        assertThatThrownBy(() -> cipher.decrypt(other, "test", secret.keyCiphertext(), secret.keyIv(), secret.dekCiphertext()))
                .isInstanceOf(GatewayException.class);
    }
}