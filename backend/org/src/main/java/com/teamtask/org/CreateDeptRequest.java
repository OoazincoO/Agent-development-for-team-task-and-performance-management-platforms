package com.teamtask.org;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateDeptRequest(
        @NotBlank(message = "不能为空") @Size(max = 100, message = "长度超出限制") String name,
        String parentId
) {
}
