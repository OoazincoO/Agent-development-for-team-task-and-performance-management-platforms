package com.teamtask.aiassistant.draft;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.springframework.stereotype.Component;

@Component
public class DraftCipher {

    private final SecretKey key;
    private final ObjectMapper mapper;
    private final SecureRandom random = new SecureRandom();

    public DraftCipher(SecretKey key, ObjectMapper mapper) {
        this.key = key;
        this.mapper = mapper;
    }

    public JsonNode seal(JsonNode plain) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = cipher.doFinal(mapper.writeValueAsBytes(plain));
            ObjectNode wrapped = mapper.createObjectNode();
            wrapped.put("alg", "AES-256-GCM");
            wrapped.put("iv", Base64.getEncoder().encodeToString(iv));
            wrapped.put("ct", Base64.getEncoder().encodeToString(ct));
            return wrapped;
        } catch (Exception ex) {
            throw new IllegalStateException("草稿加密失败", ex);
        }
    }

    public JsonNode open(JsonNode sealed) {
        try {
            byte[] iv = Base64.getDecoder().decode(sealed.path("iv").asText());
            byte[] ct = Base64.getDecoder().decode(sealed.path("ct").asText());
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] plain = cipher.doFinal(ct);
            return mapper.readTree(new String(plain, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("草稿解密失败", ex);
        }
    }
}
