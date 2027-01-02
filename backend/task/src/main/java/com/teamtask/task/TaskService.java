package com.teamtask.task;

import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.id.SnowflakeIdGenerator;
import com.teamtask.common.outbox.OutboxRecord;
import com.teamtask.common.outbox.OutboxSink;
import com.teamtask.common.security.ActingAgent;
import com.teamtask.common.security.DataScope;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.Roles;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.PageResponse;
import com.teamtask.common.web.Pages;
import com.teamtask.common.web.TraceIds;
import com.teamtask.org.DeptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class TaskService {

    private static final List<String> BOARD_STATUSES = List.of(
            "TODO", "IN_PROGRESS", "PENDING_ACCEPT", "DONE", "CLOSED");
    private static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2", "P3");

    private final TaskRepository tasks;
    private final DeptRepository depts;
    private final AuditSink audit;
    private final OutboxSink outbox;
    private final SnowflakeIdGenerator ids;

    public TaskService(
            TaskRepository tasks,
            DeptRepository depts,
            AuditSink audit,
            OutboxSink outbox,
            SnowflakeIdGenerator ids) {
        this.tasks = tasks;
        this.depts = depts;
        this.audit = audit;
        this.outbox = outbox;
        this.ids = ids;
    }

    @Transactional
    public PageResponse<TaskSummaryResponse> list(
            TeamPrincipal actor,
            int page,
            int size,
            String status,
            String assigneeId,
            String priority,
            LocalDate dueFrom,
            LocalDate dueTo,
            Boolean overdue,
            Boolean blocked) {
        requirePermission(actor, Permissions.TASK_READ, "TASK_READ", null);
        Pages.Window window = Pages.of(page, size);
        List<Long> deptIds = visibleDeptIds(actor);
        Long assignee = parseOptionalId(assigneeId);
        List<TaskRow> rows = tasks.listVisible(
                actor.tenantId(), actor.dataScope(), actor.userId(), deptIds,
                status, assignee, priority, dueFrom, dueTo, overdue, blocked,
                window.offset(), window.size());
        List<TaskRow> allVisible = tasks.listBoard(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        List<TaskSummaryResponse> items = rows.stream().map(row -> toSummary(actor, row, allVisible)).toList();
        long total = tasks.countVisible(
                actor.tenantId(), actor.dataScope(), actor.userId(), deptIds,
                status, assignee, priority, dueFrom, dueTo, overdue, blocked);
        return new PageResponse<>(items, total);
    }

    @Transactional
    public BoardResponse board(TeamPrincipal actor, String dim) {
        requirePermission(actor, Permissions.TASK_READ, "TASK_READ", null);
        if (dim == null || dim.isBlank()) {
            dim = "status";
        }
        if (!"status".equals(dim)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "本期只支持按状态分列");
        }
        List<Long> deptIds = visibleDeptIds(actor);
        List<TaskRow> visible = tasks.listBoard(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        List<BoardColumnResponse> columns = new ArrayList<>();
        for (String status : BOARD_STATUSES) {
            List<TaskSummaryResponse> cards = visible.stream()
                    .filter(task -> status.equals(task.status()))
                    .map(task -> toSummary(actor, task, visible))
                    .toList();
            columns.add(new BoardColumnResponse(status, cards));
        }
        return new BoardResponse("status", columns);
    }

    @Transactional
    public TaskDetailResponse get(TeamPrincipal actor, long taskId) {
        TaskRow task = requireVisible(actor, taskId, "TASK_READ");
        requirePermission(actor, Permissions.TASK_READ, "TASK_READ", Long.toString(taskId));
        return toDetail(actor, task);
    }

    @Transactional
    public TaskDetailResponse create(TeamPrincipal actor, TaskWriteRequest request) {
        requirePermission(actor, Permissions.TASK_WRITE, "TASK_WRITE", null);
        long assigneeId = parseId(request.assigneeId(), "assigneeId");
        Long assigneeDept = tasks.userDept(actor.tenantId(), assigneeId);
        if (assigneeDept == null) {
            throw ApiException.unprocessable("负责人不存在或已停用");
        }
        if (actor.dataScope() == DataScope.SELF && assigneeId != actor.userId()) {
            deny(actor, "TASK_WRITE", null, "assign_others");
            throw ApiException.forbidden("只能为自己创建任务");
        }
        if (actor.dataScope() == DataScope.DEPT_AND_SUB && !visibleDeptIds(actor).contains(assigneeDept)
                && assigneeId != actor.userId()) {
            deny(actor, "TASK_WRITE", null, "assignee_out_of_scope");
            throw ApiException.forbidden("不能把任务分配给数据范围外的成员");
        }
        String priority = request.priority() == null || request.priority().isBlank() ? "P2" : request.priority();
        if (!PRIORITIES.contains(priority)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "优先级不合法");
        }
        Long parentId = parseOptionalId(request.parentId());
        if (parentId != null) {
            TaskRow parent = requireVisible(actor, parentId, "TASK_WRITE");
            if (parent.parentId() != null) {
                throw ApiException.unprocessable("任务最多两级");
            }
            if (request.dueDate().isAfter(parent.dueDate())) {
                throw ApiException.unprocessable("子任务截止日不得晚于父任务截止日");
            }
        }
        long taskId = ids.next();
        TaskRow row = new TaskRow(
                taskId, actor.tenantId(), parentId, request.title().trim(), request.description(),
                TaskStatus.TODO.name(), priority, assigneeId, assigneeDept, actor.userId(),
                request.dueDate(), null, request.estimateHours(), false, null, null, 0, true, false,
                "MANUAL", null, Instant.now(), null, null, null, null, null, 0, false);
        tasks.insert(row);
        tasks.replaceParticipants(actor.tenantId(), taskId, parseIds(request.participantIds()));
        if (parentId != null) {
            tasks.markParentNotLeaf(actor.tenantId(), parentId);
        }
        tasks.insertTransition(
                actor.tenantId(), ids.next(), taskId, null, TaskStatus.TODO.name(), "create",
                actor.userId(), ActingAgent.current(), null, null, assigneeId, assigneeDept, TraceIds.current());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("to_status", TaskStatus.TODO.name());
        payload.put("creator_id", actor.userId());
        payload.put("assignee_id", assigneeId);
        payload.put("dept_id", assigneeDept);
        payload.put("parent_id", parentId);
        payload.put("is_leaf", true);
        payload.put("priority", priority);
        payload.put("due_date", request.dueDate().toString());
        payload.put("is_backfill", false);
        payload.put("source", "MANUAL");
        outbox.append(new OutboxRecord(actor.tenantId(), "task", taskId, "task.created", payload, traceparent()));
        if (parentId != null) {
            Map<String, Object> sub = new LinkedHashMap<>();
            sub.put("parent_id", parentId);
            sub.put("source", "MANUAL");
            outbox.append(new OutboxRecord(
                    actor.tenantId(), "task", taskId, "task.subtask.created_manually", sub, traceparent()));
        }
        audit.record(success(actor, "TASK_CREATE", taskId, Map.of("assignee_id", assigneeId)));
        return toDetail(actor, tasks.find(actor.tenantId(), taskId).orElseThrow());
    }

    @Transactional
    public TaskDetailResponse patch(TeamPrincipal actor, long taskId, TaskWriteRequest request) {
        TaskRow task = requireVisible(actor, taskId, "TASK_WRITE");
        requirePermission(actor, Permissions.TASK_WRITE, "TASK_WRITE", Long.toString(taskId));
        if (request.version() == null) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "缺少任务版本号");
        }
        if (task.version() != request.version()) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
        if (TaskStatus.CLOSED.name().equals(task.status()) || TaskStatus.DONE.name().equals(task.status())) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "已完成或已关闭的任务不能编辑");
        }
        if (!canEdit(actor, task)) {
            denyVisible(actor, "TASK_WRITE", taskId, "not_editor");
            throw ApiException.forbidden("没有编辑该任务的权限");
        }
        String title = request.title() == null || request.title().isBlank() ? task.title() : request.title().trim();
        String description = request.description() == null ? task.description() : request.description();
        String priority = request.priority() == null || request.priority().isBlank() ? task.priority() : request.priority();
        if (!PRIORITIES.contains(priority)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "优先级不合法");
        }
        int updated = tasks.updateVersioned(
                actor.tenantId(), taskId, request.version(),
                "title = ?, description = ?, priority = ?, estimate_hours = ?, search_tsv = to_tsvector('simple', coalesce(?, '') || ' ' || coalesce(?, ''))",
                title, description, priority, request.estimateHours(), title, description);
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
        if (request.participantIds() != null) {
            tasks.replaceParticipants(actor.tenantId(), taskId, parseIds(request.participantIds()));
        }
        audit.record(success(actor, "TASK_UPDATE", taskId, Map.of()));
        return toDetail(actor, tasks.find(actor.tenantId(), taskId).orElseThrow());
    }

    @Transactional
    public TaskDetailResponse transit(TeamPrincipal actor, long taskId, String actionName, TransitRequest request) {
        TaskRow task = requireVisible(actor, taskId, "TASK_READ");
        TaskAction action = TaskAction.parse(actionName);
        if (action == null) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "无法识别的状态动作");
        }
        if (request.version() == null) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "缺少任务版本号");
        }
        TaskRow locked = tasks.lock(actor.tenantId(), taskId).orElseThrow(() -> ApiException.notFound("任务不存在"));
        if (locked.version() != request.version()) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
        applyTransition(actor, locked, action, trim(request.reason()), trim(request.closeReason()));
        return toDetail(actor, tasks.find(actor.tenantId(), taskId).orElseThrow());
    }

    @Transactional
    public TaskDetailResponse changeBlocked(TeamPrincipal actor, long taskId, BlockedRequest request) {
        TaskRow task = requireVisible(actor, taskId, "TASK_WRITE");
        TaskRow locked = tasks.lock(actor.tenantId(), taskId).orElseThrow(() -> ApiException.notFound("任务不存在"));
        if (locked.version() != request.version()) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
        if (!canBlock(actor, locked)) {
            denyVisible(actor, "TASK_BLOCK", taskId, "not_assignee_or_leader");
            throw ApiException.forbidden("只有负责人或主管可以设置或取消阻塞");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            throw ApiException.unprocessable("设置或取消阻塞必须填写原因");
        }
        List<Long> deps = parseIds(request.dependencyTaskIds());
        if (deps.isEmpty()) {
            throw ApiException.unprocessable("设置或取消阻塞必须填写依赖项");
        }
        List<Long> deptIds = visibleDeptIds(actor);
        for (Long dep : deps) {
            TaskRow dependency = dep == taskId ? null : tasks.find(actor.tenantId(), dep).orElse(null);
            if (dependency == null
                    || !tasks.visible(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds, dependency)) {
                throw ApiException.unprocessable("依赖项不合法");
            }
        }
        boolean blocked = Boolean.TRUE.equals(request.blocked());
        String reason = blocked ? request.reason().trim() : null;
        int updated = tasks.updateVersioned(
                actor.tenantId(), taskId, request.version(),
                "blocked = ?, blocked_reason = ?",
                blocked, reason);
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
        if (blocked) {
            tasks.replaceDependencies(actor.tenantId(), taskId, deps);
        } else {
            tasks.replaceDependencies(actor.tenantId(), taskId, List.of());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("blocked", blocked);
        payload.put("operator_id", actor.userId());
        payload.put("assignee_id", locked.assigneeId());
        payload.put("dept_id", locked.deptId());
        outbox.append(new OutboxRecord(
                actor.tenantId(), "task", taskId, "task.blocked_changed", payload, traceparent()));
        audit.record(success(actor, blocked ? "TASK_BLOCK" : "TASK_UNBLOCK", taskId, Map.of("reason", request.reason().trim())));
        return toDetail(actor, tasks.find(actor.tenantId(), taskId).orElseThrow());
    }

    @Transactional
    public DueChangeResponse requestDueChange(TeamPrincipal actor, long taskId, DueChangeRequest request) {
        TaskRow task = requireVisible(actor, taskId, "TASK_WRITE");
        if (!DueReasonType.valid(request.reasonType())) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "改期原因类型不合法");
        }
        if (request.version() != null && task.version() != request.version()) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
        boolean leader = isLeader(actor);
        if (!leader && actor.userId() != task.assigneeId()) {
            denyVisible(actor, "TASK_DUE_CHANGE", taskId, "not_assignee");
            throw ApiException.forbidden("只有负责人可以申请改期");
        }
        if (task.parentId() != null) {
            TaskRow parent = tasks.find(actor.tenantId(), task.parentId()).orElse(null);
            if (parent != null && request.newDueDate().isAfter(parent.dueDate())) {
                throw ApiException.unprocessable("子任务截止日不得晚于父任务截止日");
            }
        }
        long changeId = ids.next();
        if (leader) {
            boolean resets = "REQUIREMENT_CHANGE".equals(request.reasonType());
            applyDueDate(actor, task, request.newDueDate(), resets);
            tasks.insertDueChange(
                    actor.tenantId(), changeId, taskId, task.dueDate(), request.newDueDate(),
                    request.reasonType(), request.reason(), actor.userId(), actor.userId(),
                    "APPLIED", resets, Instant.now(), TraceIds.current());
            emitDueChanged(actor, task, request.newDueDate(), request.reasonType(), actor.userId(), resets);
            audit.record(success(actor, "TASK_DUE_APPLY", taskId, Map.of("resets_baseline", resets)));
            return dueResponse(tasks.findDueChange(actor.tenantId(), changeId).orElseThrow());
        }
        tasks.insertDueChange(
                actor.tenantId(), changeId, taskId, task.dueDate(), request.newDueDate(),
                request.reasonType(), request.reason(), actor.userId(), null,
                "PENDING", false, null, TraceIds.current());
        audit.record(success(actor, "TASK_DUE_REQUEST", taskId, Map.of("reason_type", request.reasonType())));
        return dueResponse(tasks.findDueChange(actor.tenantId(), changeId).orElseThrow());
    }

    @Transactional
    public DueChangeResponse decideDueChange(TeamPrincipal actor, long changeId, DueChangeDecisionRequest request) {
        requirePermission(actor, Permissions.TASK_DUE_APPROVE, "TASK_DUE_APPROVE", Long.toString(changeId));
        TaskRepository.DueChangeRow change = tasks.findDueChange(actor.tenantId(), changeId).orElse(null);
        if (change == null) {
            hide(actor, "TASK_DUE_APPROVE", changeId, "not_found");
        }
        TaskRow task = requireVisible(actor, change.taskId(), "TASK_DUE_APPROVE");
        if (!"PENDING".equals(change.status())) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "改期申请已处理");
        }
        boolean approved = request == null || request.approved() == null || Boolean.TRUE.equals(request.approved());
        if (!approved) {
            int updated = tasks.decideDueChange(actor.tenantId(), changeId, "REJECTED", actor.userId(), false);
            if (updated != 1) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "改期申请已处理");
            }
            audit.record(success(actor, "TASK_DUE_REJECT", task.id(), Map.of()));
            return dueResponse(tasks.findDueChange(actor.tenantId(), changeId).orElseThrow());
        }
        boolean resets = "REQUIREMENT_CHANGE".equals(change.reasonType());
        applyDueDate(actor, task, change.newDueDate(), resets);
        int updated = tasks.decideDueChange(actor.tenantId(), changeId, "APPROVED", actor.userId(), resets);
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "改期申请已处理");
        }
        emitDueChanged(actor, task, change.newDueDate(), change.reasonType(), actor.userId(), resets);
        audit.record(success(actor, "TASK_DUE_APPROVE", task.id(), Map.of("resets_baseline", resets)));
        return dueResponse(tasks.findDueChange(actor.tenantId(), changeId).orElseThrow());
    }

    @Transactional
    public IdsResponse createSubtasks(TeamPrincipal actor, long parentId, SubtaskBatchRequest request) {
        requirePermission(actor, Permissions.TASK_WRITE, "TASK_WRITE", Long.toString(parentId));
        if (request == null || request.subtasks() == null || request.subtasks().isEmpty()) {
            throw ApiException.unprocessable("子任务列表不能为空");
        }
        if (request.subtasks().size() > 20) {
            throw ApiException.unprocessable("一次最多创建 20 条子任务");
        }
        String source = request.source() == null || request.source().isBlank() ? "AI_SPLIT" : request.source();
        if (!"AI_SPLIT".equals(source)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "子任务来源必须是 AI_SPLIT");
        }
        if (request.draftId() == null) {
            throw ApiException.unprocessable("AI 拆解子任务必须带 draftId");
        }
        TaskRow parent = requireVisible(actor, parentId, "TASK_WRITE");
        if (parent.parentId() != null) {
            throw ApiException.unprocessable("任务最多两级");
        }
        if (TaskStatus.CLOSED.name().equals(parent.status()) || TaskStatus.DONE.name().equals(parent.status())) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "已完成或已关闭的父任务不能再拆解");
        }
        List<Long> created = new ArrayList<>();
        Map<Integer, Long> byIndex = new HashMap<>();
        Set<Integer> seenIndex = new HashSet<>();
        int fallbackIndex = 0;
        for (SubtaskBatchRequest.SubtaskItemRequest item : request.subtasks()) {
            if (item == null || item.title() == null || item.title().isBlank()) {
                throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "子任务标题不能为空");
            }
            String title = item.title().trim();
            if (title.length() > 200) {
                throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "子任务标题过长");
            }
            int index = item.index() == null ? fallbackIndex : item.index();
            fallbackIndex++;
            if (!seenIndex.add(index)) {
                throw ApiException.unprocessable("子任务序号重复");
            }
            long assigneeId = item.assigneeId() == null || item.assigneeId().isBlank()
                    ? parent.assigneeId() : parseId(item.assigneeId(), "assigneeId");
            Long assigneeDept = tasks.userDept(actor.tenantId(), assigneeId);
            if (assigneeDept == null) {
                throw ApiException.unprocessable("负责人不存在或已停用");
            }
            if (actor.dataScope() == DataScope.SELF && assigneeId != actor.userId()) {
                deny(actor, "TASK_WRITE", Long.toString(parentId), "assign_others");
                throw ApiException.forbidden("只能为自己创建任务");
            }
            if (actor.dataScope() == DataScope.DEPT_AND_SUB && !visibleDeptIds(actor).contains(assigneeDept)
                    && assigneeId != actor.userId()) {
                deny(actor, "TASK_WRITE", Long.toString(parentId), "assignee_out_of_scope");
                throw ApiException.forbidden("不能把任务分配给数据范围外的成员");
            }
            String priority = item.priority() == null || item.priority().isBlank() ? parent.priority() : item.priority();
            if (!PRIORITIES.contains(priority)) {
                throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "优先级不合法");
            }
            LocalDate dueDate = parent.dueDate();
            if (item.dueDate() != null && !item.dueDate().isBlank()) {
                try {
                    dueDate = LocalDate.parse(item.dueDate());
                } catch (RuntimeException ex) {
                    throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "截止日期不合法");
                }
            }
            if (dueDate.isAfter(parent.dueDate())) {
                throw ApiException.unprocessable("子任务截止日不得晚于父任务截止日");
            }
            String description = item.description();
            if ((description == null || description.isBlank()) && item.acceptance() != null && !item.acceptance().isBlank()) {
                description = item.acceptance().trim();
            }
            BigDecimal hours = item.estimateHours();
            long taskId = ids.next();
            TaskRow row = new TaskRow(
                    taskId, actor.tenantId(), parentId, title, description,
                    TaskStatus.TODO.name(), priority, assigneeId, assigneeDept, actor.userId(),
                    dueDate, null, hours, false, null, null, 0, true, false,
                    "AI_SPLIT", request.draftId(), Instant.now(), null, null, null, null, null, 0, false);
            tasks.insert(row);
            if (request.aiTraceId() != null && !request.aiTraceId().isBlank()) {
                tasks.updateAiTrace(actor.tenantId(), taskId, request.aiTraceId().trim());
            }
            tasks.insertTransition(
                    actor.tenantId(), ids.next(), taskId, null, TaskStatus.TODO.name(), "create",
                    actor.userId(), ActingAgent.current(), null, null, assigneeId, assigneeDept, TraceIds.current());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("to_status", TaskStatus.TODO.name());
            payload.put("creator_id", actor.userId());
            payload.put("assignee_id", assigneeId);
            payload.put("dept_id", assigneeDept);
            payload.put("parent_id", parentId);
            payload.put("is_leaf", true);
            payload.put("priority", priority);
            payload.put("due_date", dueDate.toString());
            payload.put("is_backfill", false);
            payload.put("source", "AI_SPLIT");
            payload.put("ai_draft_id", request.draftId());
            outbox.append(new OutboxRecord(actor.tenantId(), "task", taskId, "task.created", payload, traceparent()));
            audit.record(success(actor, "TASK_CREATE", taskId, Map.of(
                    "assignee_id", assigneeId,
                    "source", "AI_SPLIT",
                    "draft_id", request.draftId(),
                    "parent_id", parentId)));
            created.add(taskId);
            byIndex.put(index, taskId);
        }
        tasks.markParentNotLeaf(actor.tenantId(), parentId);
        for (SubtaskBatchRequest.SubtaskItemRequest item : request.subtasks()) {
            int index = item.index() == null ? createdIndex(request.subtasks(), item) : item.index();
            Long taskId = byIndex.get(index);
            if (taskId == null || item.dependsOn() == null || item.dependsOn().isEmpty()) {
                continue;
            }
            List<Long> deps = new ArrayList<>();
            for (Integer depIndex : item.dependsOn()) {
                Long depId = depIndex == null ? null : byIndex.get(depIndex);
                if (depId == null || depId.equals(taskId)) {
                    throw ApiException.unprocessable("子任务依赖不合法");
                }
                deps.add(depId);
            }
            tasks.replaceDependencies(actor.tenantId(), taskId, deps);
        }
        return new IdsResponse(List.copyOf(created));
    }

    @Transactional
    public IdsResponse batchClose(TeamPrincipal actor, BatchCloseRequest request) {
        requirePermission(actor, Permissions.TASK_WRITE, "TASK_WRITE", null);
        if (request == null || request.ids() == null || request.ids().isEmpty()) {
            throw ApiException.unprocessable("关闭列表不能为空");
        }
        String closeReason = request.close_reason() == null || request.close_reason().isBlank()
                ? "CANCELLED" : request.close_reason().trim();
        if (!"CANCELLED".equals(closeReason) || !CloseReason.valid(closeReason)) {
            throw ApiException.unprocessable("批量撤销只接受 close_reason=CANCELLED");
        }
        List<Long> idsToClose = request.ids().stream().distinct().sorted().toList();
        List<TaskRow> locked = new ArrayList<>();
        for (Long taskId : idsToClose) {
            if (taskId == null) {
                throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "任务 id 不合法");
            }
            TaskRow visible = tasks.find(actor.tenantId(), taskId).orElse(null);
            List<Long> deptIds = visibleDeptIds(actor);
            if (visible == null || !tasks.visible(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds, visible)) {
                hide(actor, "TASK_CLOSE", taskId, visible == null ? "not_found" : "out_of_scope");
            }
            TaskRow row = tasks.lock(actor.tenantId(), taskId).orElseThrow(() -> ApiException.notFound("任务不存在"));
            locked.add(row);
        }
        Instant now = Instant.now();
        for (TaskRow task : locked) {
            if (!"AI_SPLIT".equals(task.source())) {
                throw ApiException.unprocessable("只能撤销 AI 创建的子任务");
            }
            if (actor.userId() != task.creatorId() && actor.userId() != task.assigneeId() && !isLeader(actor)) {
                denyVisible(actor, "TASK_CLOSE", task.id(), "not_creator_or_assignee");
                throw ApiException.forbidden("没有关闭该任务的权限");
            }
            TaskStatus from = TaskStatus.valueOf(task.status());
            if (from == TaskStatus.DONE || from == TaskStatus.CLOSED) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "已完成或已关闭的任务不能关闭");
            }
            if (from != TaskStatus.TODO && from != TaskStatus.IN_PROGRESS && from != TaskStatus.PENDING_ACCEPT) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "非法状态迁移");
            }
            Long lastOperator = tasks.lastTransitionOperator(actor.tenantId(), task.id());
            boolean contentEdited = task.version() > 0 && TaskStatus.TODO.name().equals(task.status())
                    && tasks.transitionCount(actor.tenantId(), task.id()) <= 1;
            if ((lastOperator != null && lastOperator != actor.userId()) || contentEdited) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人修改");
            }
            int updated = tasks.updateVersioned(
                    actor.tenantId(), task.id(), task.version(),
                    "status = ?, close_reason = ?, closed_at = ?",
                    TaskStatus.CLOSED.name(), closeReason, java.sql.Timestamp.from(now));
            if (updated != 1) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
            }
            tasks.insertTransition(
                    actor.tenantId(), ids.next(), task.id(), from.name(), TaskStatus.CLOSED.name(), "close",
                    actor.userId(), ActingAgent.current(), closeReason, closeReason,
                    task.assigneeId(), task.deptId(), TraceIds.current());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("action", "close");
            payload.put("from_status", from.name());
            payload.put("to_status", TaskStatus.CLOSED.name());
            payload.put("operator_id", actor.userId());
            payload.put("assignee_id", task.assigneeId());
            payload.put("dept_id", task.deptId());
            payload.put("is_leaf", task.leaf());
            payload.put("close_reason", closeReason);
            payload.put("closed_at", now.toString());
            outbox.append(new OutboxRecord(
                    actor.tenantId(), "task", task.id(), "task.status_changed", payload, traceparent()));
            audit.record(success(actor, "TASK_CLOSE", task.id(), Map.of(
                    "from_status", from.name(),
                    "to_status", TaskStatus.CLOSED.name(),
                    "close_reason", closeReason)));
        }
        return new IdsResponse(idsToClose);
    }

    private static int createdIndex(List<SubtaskBatchRequest.SubtaskItemRequest> items, SubtaskBatchRequest.SubtaskItemRequest target) {
        int index = 0;
        for (SubtaskBatchRequest.SubtaskItemRequest item : items) {
            if (item == target) {
                return item.index() == null ? index : item.index();
            }
            index++;
        }
        return 0;
    }

    private void applyTransition(TeamPrincipal actor, TaskRow task, TaskAction action, String reason, String closeReason) {
        TaskStatus from = TaskStatus.valueOf(task.status());
        if (from == TaskStatus.CLOSED) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "已关闭的任务不能再迁移");
        }
        TaskStatus to = switch (action) {
            case start -> TaskStatus.IN_PROGRESS;
            case submit -> TaskStatus.PENDING_ACCEPT;
            case accept -> TaskStatus.DONE;
            case reject, reopen -> TaskStatus.IN_PROGRESS;
            case close -> TaskStatus.CLOSED;
        };
        boolean legal = switch (action) {
            case start -> from == TaskStatus.TODO;
            case submit -> from == TaskStatus.IN_PROGRESS;
            case accept, reject -> from == TaskStatus.PENDING_ACCEPT;
            case reopen -> from == TaskStatus.DONE;
            case close -> from == TaskStatus.TODO || from == TaskStatus.IN_PROGRESS || from == TaskStatus.PENDING_ACCEPT;
        };
        if (!legal) {
            if (action == TaskAction.close && from == TaskStatus.DONE) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "已完成的任务不能关闭");
            }
            throw ApiException.conflict(ErrorCode.CONFLICT, "非法状态迁移");
        }
        authorizeAction(actor, task, action);
        if (action == TaskAction.submit) {
            boolean unfinished = tasks.children(actor.tenantId(), task.id()).stream()
                    .anyMatch(child -> !TaskStatus.DONE.name().equals(child.status())
                            && !TaskStatus.CLOSED.name().equals(child.status()));
            if (unfinished) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "子任务未全部完成或关闭，无法提交验收");
            }
        }
        if ((action == TaskAction.reject || action == TaskAction.reopen) && reason.isBlank()) {
            throw ApiException.unprocessable(action == TaskAction.reject ? "驳回时必须填写原因" : "重新打开时必须填写原因");
        }
        if (action == TaskAction.close && !CloseReason.valid(closeReason)) {
            throw ApiException.unprocessable("关闭时必须填写关闭原因");
        }

        Instant now = Instant.now();
        StringBuilder set = new StringBuilder("status = ?");
        List<Object> args = new ArrayList<>();
        args.add(to.name());
        Instant firstInProgress = task.firstInProgressAt();
        LocalDate baseline = task.baselineDueDate();
        Instant lastSubmitted = task.lastSubmittedAt();
        Instant acceptedSubmitted = task.acceptedSubmittedAt();
        Instant completedAt = task.completedAt();
        Instant closedAt = task.closedAt();
        int rework = task.reworkCount();
        String storedClose = task.closeReason();
        if (action == TaskAction.start && task.firstInProgressAt() == null) {
            firstInProgress = now;
            baseline = task.dueDate();
            set.append(", first_in_progress_at = ?, baseline_due_date = ?");
            args.add(java.sql.Timestamp.from(firstInProgress));
            args.add(java.sql.Date.valueOf(baseline));
        }
        if (action == TaskAction.submit) {
            lastSubmitted = now;
            set.append(", last_submitted_at = ?");
            args.add(java.sql.Timestamp.from(lastSubmitted));
        }
        if (action == TaskAction.accept) {
            acceptedSubmitted = task.lastSubmittedAt();
            completedAt = now;
            set.append(", accepted_submitted_at = ?, completed_at = ?");
            args.add(acceptedSubmitted == null ? null : java.sql.Timestamp.from(acceptedSubmitted));
            args.add(java.sql.Timestamp.from(completedAt));
        }
        if (action == TaskAction.reopen) {
            completedAt = null;
            acceptedSubmitted = null;
            rework = task.reworkCount() + 1;
            set.append(", completed_at = NULL, accepted_submitted_at = NULL, rework_count = ?");
            args.add(rework);
        }
        if (action == TaskAction.close) {
            storedClose = closeReason;
            closedAt = now;
            set.append(", close_reason = ?, closed_at = ?");
            args.add(storedClose);
            args.add(java.sql.Timestamp.from(closedAt));
        }
        int updated = tasks.updateVersioned(actor.tenantId(), task.id(), task.version(), set.toString(), args.toArray());
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
        String transitionReason = action == TaskAction.close ? closeReason : (reason.isBlank() ? null : reason);
        tasks.insertTransition(
                actor.tenantId(), ids.next(), task.id(), from.name(), to.name(), action.name(),
                actor.userId(), ActingAgent.current(), transitionReason, action == TaskAction.close ? closeReason : null,
                task.assigneeId(), task.deptId(), TraceIds.current());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", action.name());
        payload.put("from_status", from.name());
        payload.put("to_status", to.name());
        payload.put("operator_id", actor.userId());
        payload.put("assignee_id", task.assigneeId());
        payload.put("dept_id", task.deptId());
        payload.put("is_leaf", task.leaf());
        if (action == TaskAction.start && task.firstInProgressAt() == null) {
            payload.put("first_in_progress_at", firstInProgress.toString());
            payload.put("baseline_due_date", baseline.toString());
        }
        if (action == TaskAction.submit) {
            payload.put("last_submitted_at", lastSubmitted.toString());
        }
        if (action == TaskAction.accept) {
            payload.put("accepted_submitted_at", acceptedSubmitted == null ? null : acceptedSubmitted.toString());
            payload.put("completed_at", completedAt.toString());
        }
        if (action == TaskAction.reopen) {
            payload.put("rework_count", rework);
            payload.put("completed_at_cleared", true);
            payload.put("accepted_submitted_at_cleared", true);
        }
        if (action == TaskAction.close) {
            payload.put("close_reason", closeReason);
            payload.put("closed_at", closedAt.toString());
        }
        outbox.append(new OutboxRecord(
                actor.tenantId(), "task", task.id(), "task.status_changed", payload, traceparent()));
        audit.record(success(actor, "TASK_" + action.name().toUpperCase(), task.id(), Map.of(
                "from_status", from.name(),
                "to_status", to.name())));
    }

    private void authorizeAction(TeamPrincipal actor, TaskRow task, TaskAction action) {
        switch (action) {
            case start -> {
                if (actor.userId() != task.assigneeId()) {
                    denyVisible(actor, "TASK_START", task.id(), "not_assignee");
                    throw ApiException.forbidden("只有负责人可以开始任务");
                }
            }
            case submit -> {
                if (actor.userId() != task.assigneeId()) {
                    denyVisible(actor, "TASK_SUBMIT", task.id(), "not_assignee");
                    throw ApiException.forbidden("只有负责人可以提交验收");
                }
            }
            case accept -> {
                if (actor.userId() == task.assigneeId()) {
                    denyVisible(actor, "TASK_ACCEPT", task.id(), "self_accept");
                    throw ApiException.forbidden("不能验收自己的任务");
                }
                if (!canAccept(actor, task)) {
                    denyVisible(actor, "TASK_ACCEPT", task.id(), "not_creator_or_leader");
                    throw ApiException.forbidden("需创建人或主管验收");
                }
            }
            case reject, reopen -> {
                if (actor.userId() != task.creatorId() && !isLeader(actor)) {
                    denyVisible(actor, action == TaskAction.reject ? "TASK_REJECT" : "TASK_REOPEN", task.id(), "not_creator_or_leader");
                    throw ApiException.forbidden(action == TaskAction.reject ? "只有创建人或主管可以驳回" : "只有创建人或主管可以重新打开");
                }
            }
            case close -> {
                if (!isLeader(actor) || !actor.hasPermission(Permissions.TASK_CLOSE)) {
                    denyVisible(actor, "TASK_CLOSE", task.id(), "not_leader");
                    throw ApiException.forbidden("只有部门主管可以关闭任务");
                }
            }
        }
    }

    private boolean canAccept(TeamPrincipal actor, TaskRow task) {
        if (isLeader(actor)) {
            return true;
        }
        return actor.userId() == task.creatorId() && actor.userId() != task.assigneeId();
    }

    private boolean canEdit(TeamPrincipal actor, TaskRow task) {
        return isLeader(actor) || actor.userId() == task.creatorId() || actor.userId() == task.assigneeId();
    }

    private boolean canBlock(TeamPrincipal actor, TaskRow task) {
        return actor.userId() == task.assigneeId() || isLeader(actor);
    }

    private boolean isLeader(TeamPrincipal actor) {
        return actor.roles().contains(Roles.DEPT_LEADER) || actor.superAdmin();
    }

    private void applyDueDate(TeamPrincipal actor, TaskRow task, LocalDate newDue, boolean resetsBaseline) {
        String sql = resetsBaseline ? "due_date = ?, baseline_due_date = ?" : "due_date = ?";
        int updated = resetsBaseline
                ? tasks.updateVersioned(actor.tenantId(), task.id(), task.version(), sql, java.sql.Date.valueOf(newDue), java.sql.Date.valueOf(newDue))
                : tasks.updateVersioned(actor.tenantId(), task.id(), task.version(), sql, java.sql.Date.valueOf(newDue));
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "任务已被他人更新，请刷新看板");
        }
    }

    private void emitDueChanged(
            TeamPrincipal actor, TaskRow task, LocalDate newDue, String reasonType, long approvedBy, boolean resets) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("old_due_date", task.dueDate().toString());
        payload.put("new_due_date", newDue.toString());
        payload.put("reason_type", reasonType);
        payload.put("changed_by", actor.userId());
        payload.put("approved_by", approvedBy);
        payload.put("resets_baseline", resets);
        outbox.append(new OutboxRecord(
                actor.tenantId(), "task", task.id(), "task.deadline_changed", payload, traceparent()));
    }

    private TaskRow requireVisible(TeamPrincipal actor, long taskId, String action) {
        TaskRow task = tasks.find(actor.tenantId(), taskId).orElse(null);
        List<Long> deptIds = visibleDeptIds(actor);
        if (task == null || !tasks.visible(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds, task)) {
            hide(actor, action, taskId, task == null ? "not_found" : "out_of_scope");
        }
        return task;
    }

    private void requirePermission(TeamPrincipal actor, String permission, String action, String resourceId) {
        if (!actor.hasPermission(permission)) {
            audit.recordInNewTransaction(denied(actor, action, resourceId, "missing_permission"));
            throw ApiException.forbidden("没有权限");
        }
    }

    private List<Long> visibleDeptIds(TeamPrincipal actor) {
        if (actor.dataScope() != DataScope.DEPT_AND_SUB) {
            return List.of();
        }
        return depts.descendantIds(actor.tenantId(), actor.deptId());
    }

    private TaskSummaryResponse toSummary(TeamPrincipal actor, TaskRow task, List<TaskRow> pool) {
        return new TaskSummaryResponse(
                Long.toString(task.id()),
                task.title(),
                task.status(),
                task.priority(),
                new PersonView(Long.toString(task.assigneeId()), tasks.userName(actor.tenantId(), task.assigneeId())),
                task.dueDate().toString(),
                task.blocked(),
                task.version(),
                task.parentId() == null ? null : Long.toString(task.parentId()),
                childProgress(actor, task, pool));
    }

    private TaskDetailResponse toDetail(TeamPrincipal actor, TaskRow task) {
        long tenantId = actor.tenantId();
        List<TaskRow> children = visibleChildren(actor, task.id());
        TaskRow parent = visibleParent(actor, task);
        String lastReason = null;
        if (TaskStatus.IN_PROGRESS.name().equals(task.status())) {
            lastReason = tasks.lastReason(tenantId, task.id());
        }
        return new TaskDetailResponse(
                Long.toString(task.id()),
                task.title(),
                task.status(),
                task.priority(),
                new PersonView(Long.toString(task.assigneeId()), tasks.userName(tenantId, task.assigneeId())),
                task.dueDate().toString(),
                task.blocked(),
                task.version(),
                task.parentId() == null ? null : Long.toString(task.parentId()),
                childProgress(actor, task, children),
                task.description() == null ? "" : task.description(),
                new PersonView(Long.toString(task.creatorId()), tasks.userName(tenantId, task.creatorId())),
                tasks.deptName(tenantId, task.deptId()),
                task.blockedReason(),
                task.closeReason(),
                lastReason,
                parent == null ? null : parent.title());
    }

    private TaskRow visibleParent(TeamPrincipal actor, TaskRow task) {
        if (task.parentId() == null) {
            return null;
        }
        TaskRow parent = tasks.find(actor.tenantId(), task.parentId()).orElse(null);
        if (parent == null || !canSee(actor, parent)) {
            return null;
        }
        return parent;
    }

    private List<TaskRow> visibleChildren(TeamPrincipal actor, long parentId) {
        return tasks.children(actor.tenantId(), parentId).stream()
                .filter(child -> canSee(actor, child))
                .toList();
    }

    private boolean canSee(TeamPrincipal actor, TaskRow task) {
        return tasks.visible(
                actor.tenantId(), actor.dataScope(), actor.userId(), visibleDeptIds(actor), task);
    }

    private ChildProgressView childProgress(TeamPrincipal actor, TaskRow task, List<TaskRow> pool) {
        List<TaskRow> children = pool.stream()
                .filter(item -> task.id() == (item.parentId() == null ? -1 : item.parentId()))
                .filter(item -> canSee(actor, item))
                .toList();
        if (children.isEmpty()) {
            return null;
        }
        List<TaskRow> active = children.stream().filter(item -> !TaskStatus.CLOSED.name().equals(item.status())).toList();
        int done = (int) active.stream().filter(item -> TaskStatus.DONE.name().equals(item.status())).count();
        return new ChildProgressView(done, active.size());
    }

    private DueChangeResponse dueResponse(TaskRepository.DueChangeRow row) {
        return new DueChangeResponse(
                Long.toString(row.id()),
                Long.toString(row.taskId()),
                row.oldDueDate().toString(),
                row.newDueDate().toString(),
                row.reasonType(),
                row.reason(),
                Long.toString(row.applicantId()),
                row.approverId() == null ? null : Long.toString(row.approverId()),
                row.status(),
                row.resetsBaseline());
    }

    private void hide(TeamPrincipal actor, String action, long resourceId, String reason) {
        audit.recordInNewTransaction(denied(actor, action, Long.toString(resourceId), reason));
        throw ApiException.notFound("任务不存在");
    }

    private void deny(TeamPrincipal actor, String action, String resourceId, String reason) {
        audit.recordInNewTransaction(denied(actor, action, resourceId, reason));
    }

    private void denyVisible(TeamPrincipal actor, String action, long taskId, String reason) {
        audit.recordInNewTransaction(denied(actor, action, Long.toString(taskId), reason));
    }

    private static AuditRecord success(TeamPrincipal actor, String action, long taskId, Map<String, Object> detail) {
        return new AuditRecord(
                actor.tenantId(), actor.userId(), action, "task", Long.toString(taskId),
                "SUCCESS", actor.dataScope().name(), detail, null);
    }

    private static AuditRecord denied(TeamPrincipal actor, String action, String resourceId, String reason) {
        return new AuditRecord(
                actor.tenantId(), actor.userId(), action, "task", resourceId,
                "DENIED", actor.dataScope().name(), Map.of("reason", reason), null);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static long parseId(String raw, String field) {
        try {
            return Long.parseLong(raw);
        } catch (RuntimeException ex) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, field + " 不合法");
        }
    }

    private static Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return parseId(raw, "id");
    }

    private static List<Long> parseIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        for (String item : raw) {
            ids.add(parseId(item, "id"));
        }
        return ids;
    }

    private static String traceparent() {
        String traceId = TraceIds.current();
        if (traceId == null || !traceId.matches("[0-9a-f]{32}")) {
            return null;
        }
        return "00-" + traceId + "-0000000000000000-01";
    }
}
