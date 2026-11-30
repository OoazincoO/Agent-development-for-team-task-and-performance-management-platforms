package com.teamtask.llmgw.credential;

import java.util.List;

public interface CredentialVerifier {

    VerificationResult verify(String apiKey, String baseUrl, List<String> models);
}
