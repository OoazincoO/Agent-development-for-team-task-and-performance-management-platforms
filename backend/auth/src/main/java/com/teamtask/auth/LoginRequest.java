package com.teamtask.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank(message = "不能为空")
        @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9-]{1,62}$", message = "格式不正确")
        String tenantCode,
        @NotBlank(message = "不能为空")
        @Email(message = "邮箱格式不正确")
        @Size(max = 254, message = "长度超出限制")
        String email,
        @NotBlank(message = "不能为空")
        @Size(min = 8, max = 72, message = "长度必须在 8 到 72 之间")
        String password,
        String captchaId,
        String captchaCode,
        String otp
) {
}
