package com.teamtask.llmgw.credential;

public record ResolvedCredential(long credentialId, boolean platformDefault, String baseUrl, String apiKey) {

    @Override
    public String toString() {
        return "ResolvedCredential{credentialId=" + credentialId
                + ", platformDefault=" + platformDefault
                + ", baseUrl=" + baseUrl
                + "}";
    }
}