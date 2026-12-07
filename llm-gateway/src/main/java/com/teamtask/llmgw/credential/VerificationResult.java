package com.teamtask.llmgw.credential;

public record VerificationResult(boolean ok, String reason) {

    public static VerificationResult success() {
        return new VerificationResult(true, "OK");
    }

    public static VerificationResult failed(String reason) {
        return new VerificationResult(false, reason);
    }
}