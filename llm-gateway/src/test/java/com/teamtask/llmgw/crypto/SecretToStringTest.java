package com.teamtask.llmgw.crypto;

import com.teamtask.llmgw.credential.ResolvedCredential;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class SecretToStringTest {

    @Test
    void encryptedSecretDoesNotRenderCiphertext() {
        String key = "sk-test-not-a-real-key-abcd";
        EncryptedSecret secret = new EnvelopeCipher().encrypt(
                MasterKeys.decode("ERERERERERERERERERERERERERERERERERERERERERE="), "test", key);
        String rendered = secret.toString();
        assertThat(rendered).contains("abcd");
        assertThat(rendered).doesNotContain(key);
        assertThat(rendered).doesNotContain(new String(secret.keyCiphertext(), StandardCharsets.ISO_8859_1));
        assertThat(rendered).doesNotContain("keyCiphertext");
    }

    @Test
    void resolvedCredentialDoesNotRenderApiKey() {
        String key = "sk-test-not-a-real-key-abcd";
        String rendered = new ResolvedCredential(7L, true, "https://api.deepseek.com", key).toString();
        assertThat(rendered).contains("credentialId=7");
        assertThat(rendered).contains("https://api.deepseek.com");
        assertThat(rendered).doesNotContain(key);
        assertThat(rendered).doesNotContain("apiKey");
    }
}