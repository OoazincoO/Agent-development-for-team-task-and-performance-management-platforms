package com.teamtask.llmgw.crypto;

import com.teamtask.llmgw.config.GatewayProperties;
import com.teamtask.llmgw.web.GatewayException;
import org.springframework.stereotype.Component;

import java.util.Base64;

@Component
public class MasterKeys {

    private final byte[] key;
    private final String id;

    public MasterKeys(GatewayProperties properties) {
        this.id = properties.getMasterKeyId();
        this.key = decode(properties.getMasterKey());
    }

    public static byte[] decode(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(configured.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("LLM_GATEWAY_MASTER_KEY 必须是 Base64");
        }
        if (raw.length != 32) {
            throw new IllegalStateException("LLM_GATEWAY_MASTER_KEY 解码后必须是 32 字节");
        }
        return raw;
    }

    public boolean configured() {
        return key != null;
    }

    public byte[] require() {
        if (key == null) {
            throw new GatewayException(503, "MASTER_KEY_MISSING", "未配置 LLM_GATEWAY_MASTER_KEY，不能保存凭证");
        }
        return key;
    }

    public String id() {
        return id;
    }
}
