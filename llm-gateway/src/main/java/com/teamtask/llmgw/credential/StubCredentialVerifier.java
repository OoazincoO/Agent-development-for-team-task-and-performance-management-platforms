package com.teamtask.llmgw.credential;

import java.util.List;

public final class StubCredentialVerifier implements CredentialVerifier {

    @Override
    public VerificationResult verify(String apiKey, String baseUrl, List<String> models) {
        if (apiKey == null || apiKey.isBlank()) {
            return VerificationResult.failed("EMPTY");
        }
        if (apiKey.startsWith("sk-invalid")) {
            return VerificationResult.failed("AUTH_FAILED");
        }
        if (apiKey.startsWith("sk-nobalance")) {
            return VerificationResult.failed("NO_BALANCE");
        }
        return VerificationResult.success();
    }
}
