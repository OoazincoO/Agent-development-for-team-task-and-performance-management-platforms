package com.teamtask.org;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/depts")
@Tag(name = "组织")
@SecurityRequirement(name = "bearerAuth")
public class DeptController {

    private final DeptService depts;

    public DeptController(DeptService depts) {
        this.depts = depts;
    }

    @GetMapping
    @Operation(summary = "按数据范围列出部门")
    public PageResponse<DeptResponse> list(
            Authentication authentication,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return depts.list(principal(authentication), page, size);
    }

    @GetMapping("/{id}")
    @Operation(summary = "读取部门。不存在或不可见时返回 404")
    public DeptResponse get(Authentication authentication, @PathVariable long id) {
        return depts.get(principal(authentication), id);
    }

    @PostMapping
    @Operation(summary = "创建部门。写请求必须带 Idempotency-Key")
    public DeptResponse create(Authentication authentication, @Valid @RequestBody CreateDeptRequest request) {
        return depts.create(principal(authentication), request.name(), parseId(request.parentId()));
    }

    private static TeamPrincipal principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof TeamPrincipal principal)) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "未登录");
        }
        return principal;
    }

    private static Long parseId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "parentId 不是合法的数字");
        }
    }
}
