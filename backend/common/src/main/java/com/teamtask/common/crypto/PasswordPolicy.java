package com.teamtask.common.crypto;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;

import java.util.Locale;
import java.util.Set;

public final class PasswordPolicy {

    private static final Set<String> WEAK = Set.of(
            "password", "passw0rd", "12345678", "123456789", "qwerty123",
            "admin123", "admin1234", "local-demo-only", "changeme", "iloveyou",
            "password1", "abc12345"
    );

    private PasswordPolicy() {
    }

    public static void check(String password) {
        if (password == null || password.length() < 8 || password.length() > 72) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "密码长度必须在 8 到 72 之间");
        }
        boolean letter = password.chars().anyMatch(Character::isLetter);
        boolean digit = password.chars().anyMatch(Character::isDigit);
        if (!letter || !digit) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "密码必须同时包含字母和数字");
        }
        if (WEAK.contains(password.toLowerCase(Locale.ROOT))) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "密码过于常见");
        }
    }
}
