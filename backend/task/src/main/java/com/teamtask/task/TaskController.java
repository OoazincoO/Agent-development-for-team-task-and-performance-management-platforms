package com.teamtask.task;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "任务")
@SecurityRequirement(name = "bearerAuth")
public class TaskController {

    private final TaskService tasks;

    public TaskController(TaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping("/tasks")
    @Operation(summary = "按数据范围分页筛选任务")
    public PageResponse<TaskSummaryResponse> list(
            Authentication authentication,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String assigneeId,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueTo,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(required = false) Boolean blocked) {
        return tasks.list(principal(authentication), page, size, status, assigneeId, priority, dueFrom, dueTo, overdue, blocked);
    }

    @PostMapping("/tasks")
    @Operation(summary = "创建任务。必须带 Idempotency-Key")
    public TaskDetailResponse create(Authentication authentication, @Valid @RequestBody TaskWriteRequest request) {
        return tasks.create(principal(authentication), request);
    }

    @GetMapping("/tasks/board")
    @Operation(summary = "看板。dim=status 时返回前端约定的五列结构")
    public BoardResponse board(Authentication authentication, @RequestParam(defaultValue = "status") String dim) {
        return tasks.board(principal(authentication), dim);
    }

    @GetMapping("/tasks/{id}")
    @Operation(summary = "任务详情。不存在或不可见时返回 404")
    public TaskDetailResponse get(Authentication authentication, @PathVariable long id) {
        return tasks.get(principal(authentication), id);
    }

    @PatchMapping("/tasks/{id}")
    @Operation(summary = "编辑任务。必须带 version 与 Idempotency-Key")
    public TaskDetailResponse patch(
            Authentication authentication,
            @PathVariable long id,
            @Valid @RequestBody TaskWriteRequest request) {
        return tasks.patch(principal(authentication), id, request);
    }

    @PostMapping("/tasks/{id}/actions/{action}")
    @Operation(summary = "状态迁移动作。必须带 Idempotency-Key")
    public TaskDetailResponse transit(
            Authentication authentication,
            @PathVariable long id,
            @PathVariable String action,
            @Valid @RequestBody TransitRequest request) {
        return tasks.transit(principal(authentication), id, action, request);
    }

    @PostMapping("/tasks/{id}/blocked")
    @Operation(summary = "设置或取消阻塞。必须带原因和依赖项")
    public TaskDetailResponse blocked(
            Authentication authentication,
            @PathVariable long id,
            @Valid @RequestBody BlockedRequest request) {
        return tasks.changeBlocked(principal(authentication), id, request);
    }

    @PostMapping("/tasks/{id}/due-changes")
    @Operation(summary = "申请或由主管直接改期")
    public DueChangeResponse dueChange(
            Authentication authentication,
            @PathVariable long id,
            @Valid @RequestBody DueChangeRequest request) {
        return tasks.requestDueChange(principal(authentication), id, request);
    }

    @PostMapping("/due-changes/{id}/approve")
    @Operation(summary = "主管审批改期")
    public DueChangeResponse approve(
            Authentication authentication,
            @PathVariable long id,
            @RequestBody(required = false) DueChangeDecisionRequest request) {
        return tasks.decideDueChange(principal(authentication), id, request);
    }

    @PostMapping("/tasks/{parentId}/subtasks:batch")
    @Operation(summary = "批量创建 AI 拆解子任务。必须带 Idempotency-Key")
    public IdsResponse createSubtasks(
            Authentication authentication,
            @PathVariable long parentId,
            @RequestBody SubtaskBatchRequest request) {
        return tasks.createSubtasks(principal(authentication), parentId, request);
    }

    @PostMapping("/tasks:batch-close")
    @Operation(summary = "批量关闭 AI 创建的未完成子任务。必须带 Idempotency-Key")
    public IdsResponse batchClose(Authentication authentication, @RequestBody BatchCloseRequest request) {
        return tasks.batchClose(principal(authentication), request);
    }

    private static TeamPrincipal principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof TeamPrincipal principal)) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "未登录");
        }
        return principal;
    }
}
