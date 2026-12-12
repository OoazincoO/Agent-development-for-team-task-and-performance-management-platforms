package com.teamtask.llmgw.provider;

import com.teamtask.llmgw.config.BaseUrls;
import com.teamtask.llmgw.credential.CredentialVerifier;
import com.teamtask.llmgw.credential.VerificationResult;

import java.net.URI;
import java.util.List;

public final class DeepSeekCredentialVerifier implements CredentialVerifier {

    private final DeepSeekTransport transport;

    public DeepSeekCredentialVerifier(DeepSeekTransport transport) {
        this.transport = transport;
    }

    @Override
    public VerificationResult verify(String apiKey, String baseUrl, List<String> models) {
        try {
            DeepSeekHttpResponse response = transport.exchange(new DeepSeekHttpRequest(
                    "GET", URI.create(BaseUrls.models(baseUrl)), apiKey, null));
            if (response.status() == 401) {
                return VerificationResult.failed("AUTH_FAILED");
            }
            if (response.status() == 402) {
                return VerificationResult.failed("NO_BALANCE");
            }
            if (response.status() / 100 != 2) {
                return VerificationResult.failed("UPSTREAM");
            }
            return VerificationResult.success();
        } catch (RuntimeException ex) {
            return VerificationResult.failed("UPSTREAM");
        }
    }
}