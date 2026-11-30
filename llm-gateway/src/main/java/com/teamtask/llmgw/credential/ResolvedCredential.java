package com.teamtask.llmgw.credential;

public record ResolvedCredential(long credentialId, boolean platformDefault, String baseUrl, String apiKey) {
}