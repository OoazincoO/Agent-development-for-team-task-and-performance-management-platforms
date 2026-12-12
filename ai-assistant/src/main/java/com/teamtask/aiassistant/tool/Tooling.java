package com.teamtask.aiassistant.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.business.BusinessPorts.BusinessReadClient;
import com.teamtask.aiassistant.business.BusinessPorts.PersonalAccess;
import com.teamtask.aiassistant.business.BusinessPorts.SimilarTaskSource;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.orchestrator.Deadline;
import com.teamtask.aiassistant.security.DelegationToken;
import com.teamtask.aiassistant.security.ScopeDirectory;
import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.support.Hashes;
import com.teamtask.aiassistant.support.Ids;
import com.teamtask.aiassistant.trace.TraceSession;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

public final class Tooling {

    private Tooling() {
    }

    public record ToolResult(JsonNode data, int rows, boolean truncated, String errorCode) {
    }

    public record ToolContext(UserPrincipal user, DelegationToken token, String feature, TraceSession trace, String scenario,
                             Deadline deadline) {
        public ToolContext(UserPrincipal user, DelegationToken token, String feature, TraceSession trace, String scenario) {
            this(user, token, feature, trace, scenario, null);
        }
    }

    public interface ToolHandler {
        String name();

        Set<String> features();

        void validate(JsonNode args);

        ToolResult call(JsonNode args, ToolContext ctx);
    }

    @Component
    public static class ScopeGuard {
        private final PersonalAccess access;
        private final ScopeDirectory directory;

        public ScopeGuard(PersonalAccess access) {
            this(access, null);
        }

        @Autowired
        public ScopeGuard(PersonalAccess access, ScopeDirectory directory) {
            this.access = access;
            this.directory = directory;
        }

        public void check(UserPrincipal user, Long deptId, Long memberId) {
            if (deptId != null && !user.deptVisible(deptId)) {
                throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, "你没有查看该范围数据的权限");
            }
            if (memberId != null && "DEPT_AND_SUB".equals(user.dataScope()) && directory != null) {
                Long memberDept = directory.deptIdOf(user.tenantId(), memberId).orElse(null);
                if (memberDept == null || !user.deptVisible(memberDept)) {
                    throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, "你没有查看该范围数据的权限");
                }
            }
            if (memberId != null && "SUPER_ADMIN".equals(user.role()) && !access.granted(user.userId(), memberId)) {
                throw new AiException(AiErrorCode.PERSONAL_ACCESS_REQUIRED, "查看个人明细需要先提交查看申请，审批通过后 24 小时内有效");
            }
            if (memberId != null && "SELF".equals(user.dataScope()) && memberId != user.userId()) {
                throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, "你没有查看该范围数据的权限");
            }
        }
    }

    @Component
    public static class SamplePolicy {
        public ToolResult apply(ToolResult input) {
            if (input.data() == null || !input.data().path("suppressed").asBoolean(false)) {
                return input;
            }
            ObjectNode copy = input.data().deepCopy();
            strip(copy);
            copy.put("suppressed", true);
            return new ToolResult(copy, input.rows(), input.truncated(), "SAMPLE_SUPPRESSED");
        }

        private void strip(JsonNode node) {
            if (node instanceof ObjectNode object) {
                List<String> names = new java.util.ArrayList<>();
                object.fieldNames().forEachRemaining(names::add);
                for (String name : names) {
                    JsonNode child = object.get(name);
                    if (child.isNumber() && !"id".equals(name) && !"deptId".equals(name)) {
                        object.putNull(name);
                    } else {
                        strip(child);
                    }
                }
            } else if (node.isArray()) {
                node.forEach(this::strip);
            }
        }
    }

    @Component
    public static class ToolExecutor {
        private final Map<String, ToolHandler> handlers;
        private final ScopeGuard scopeGuard;
        private final SamplePolicy samplePolicy;
        private final Duration backoff;
        private final MeterRegistry meters;
        private final ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor();

        @Autowired
        public ToolExecutor(List<ToolHandler> handlers, ScopeGuard scopeGuard, SamplePolicy samplePolicy, MeterRegistry meters) {
            this(handlers, scopeGuard, samplePolicy, Duration.ofMillis(200), meters);
        }

        public ToolExecutor(List<ToolHandler> handlers, ScopeGuard scopeGuard, SamplePolicy samplePolicy,
                            Duration backoff, MeterRegistry meters) {
            this.handlers = handlers.stream().collect(Collectors.toMap(ToolHandler::name, Function.identity()));
            this.scopeGuard = scopeGuard;
            this.samplePolicy = samplePolicy;
            this.backoff = backoff;
            this.meters = meters;
        }

        public ToolResult execute(String name, JsonNode args, ToolContext ctx) {
            ToolHandler handler = handlers.get(name);
            if (handler == null || !handler.features().contains(ctx.feature())) {
                throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, "当前功能不能使用该工具");
            }
            handler.validate(args);
            scopeGuard.check(ctx.user(), longOrNull(args, "deptId"), longOrNull(args, "memberId"));
            if (ctx.deadline() == null) {
                return runAttempts(name, args, ctx, handler);
            }
            long budget = ctx.deadline().remaining().toMillis();
            Future<ToolResult> future = calls.submit(() -> runAttempts(name, args, ctx, handler));
            try {
                return future.get(Math.max(1, budget), TimeUnit.MILLISECONDS);
            } catch (TimeoutException ex) {
                future.cancel(true);
                throw new AiException(AiErrorCode.TIMEOUT_TOTAL, "生成超时，请稍后重试或手动处理");
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof AiException ai) {
                    throw ai;
                }
                if (ex.getCause() instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "工具暂时不可用");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AiException(AiErrorCode.TIMEOUT_TOTAL, "生成超时，请稍后重试或手动处理");
            }
        }

        private ToolResult runAttempts(String name, JsonNode args, ToolContext ctx, ToolHandler handler) {
            long started = System.nanoTime();
            RuntimeException last = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    ToolResult result = samplePolicy.apply(handler.call(args, ctx));
                    ctx.trace().toolCall();
                    meters.counter("ai.tool.calls", "tool", name, "status", "OK").increment();
                    ctx.trace().span(span(name, args, 200, result.rows(), "OK", null, started));
                    return result;
                } catch (AiException ex) {
                    ctx.trace().toolCall();
                    ctx.trace().span(span(name, args, ex.code().httpStatus(), 0, "ERROR", ex.code().name(), started));
                    throw ex;
                } catch (RuntimeException ex) {
                    last = ex;
                    if (ctx.deadline() != null && ctx.deadline().expired()) {
                        throw new AiException(AiErrorCode.TIMEOUT_TOTAL, "生成超时，请稍后重试或手动处理");
                    }
                    if (attempt == 0) {
                        sleep();
                    }
                }
            }
            ctx.trace().toolCall();
            ctx.trace().span(span(name, args, 503, 0, "ERROR", "UPSTREAM_UNAVAILABLE", started));
            throw last == null ? new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "工具暂时不可用") : last;
        }

        private TraceSession.Span span(String name, JsonNode args, int http, int rows, String status, String error, long started) {
            return new TraceSession.Span(Ids.spanId(), "tool." + name, "tool", name, Hashes.sha256(args.toString()),
                    http, rows, status, error, (int) ((System.nanoTime() - started) / 1_000_000L),
                    null, null, null, null, null, null);
        }

        private void sleep() {
            try {
                Thread.sleep(backoff.toMillis());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        private static Long longOrNull(JsonNode args, String field) {
            if (args == null || !args.hasNonNull(field)) {
                return null;
            }
            return args.get(field).asLong();
        }
    }

    @Component
    public static class GetTaskTool implements ToolHandler {
        private final BusinessReadClient client;

        public GetTaskTool(BusinessReadClient client) {
            this.client = client;
        }

        @Override
        public String name() {
            return "get_task";
        }

        @Override
        public Set<String> features() {
            return Set.of("DECOMPOSE");
        }

        @Override
        public void validate(JsonNode args) {
            if (args == null || !args.hasNonNull("taskId")) {
                throw new AiException(AiErrorCode.SCHEMA_INVALID, "缺少任务编号");
            }
        }

        @Override
        public ToolResult call(JsonNode args, ToolContext ctx) {
            JsonNode task = client.getTask(ctx.token(), args.get("taskId").asLong(), ctx.scenario());
            if (task == null) {
                throw new AiException(AiErrorCode.TASK_NOT_FOUND, "任务不存在");
            }
            return new ToolResult(task, 1, false, task.path("suppressed").asBoolean(false) ? "SAMPLE_SUPPRESSED" : null);
        }
    }

    @Component
    public static class SearchTasksTool implements ToolHandler {
        private final BusinessReadClient client;

        public SearchTasksTool(BusinessReadClient client) {
            this.client = client;
        }

        @Override
        public String name() {
            return "search_tasks";
        }

        @Override
        public Set<String> features() {
            return Set.of("DAILY_REPORT");
        }

        @Override
        public void validate(JsonNode args) {
            if (args != null && args.has("userId")) {
                throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, "不能指定他人身份");
            }
        }

        @Override
        public ToolResult call(JsonNode args, ToolContext ctx) {
            JsonNode data = client.searchTasks(ctx.token(), args, ctx.scenario());
            int rows = data.path("items").size();
            return new ToolResult(data, rows, false, null);
        }
    }

    @Component
    public static class DayActivityTool implements ToolHandler {
        private final BusinessReadClient client;

        public DayActivityTool(BusinessReadClient client) {
            this.client = client;
        }

        @Override
        public String name() {
            return "get_my_day_activity";
        }

        @Override
        public Set<String> features() {
            return Set.of("DAILY_REPORT");
        }

        @Override
        public void validate(JsonNode args) {
            if (args != null && args.has("userId")) {
                throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, "不能指定他人身份");
            }
        }

        @Override
        public ToolResult call(JsonNode args, ToolContext ctx) {
            String date = args == null ? null : args.path("date").asText(null);
            java.time.LocalDate day = date == null || date.isBlank()
                    ? java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
                    : java.time.LocalDate.parse(date);
            JsonNode data = client.dayActivity(ctx.token(), day, ctx.scenario());
            return new ToolResult(data, data.path("activities").size(), false,
                    data.path("suppressed").asBoolean(false) ? "SAMPLE_SUPPRESSED" : null);
        }
    }

    @Component
    public static class SimilarTaskTool implements ToolHandler {
        private final SimilarTaskSource source;

        public SimilarTaskTool(SimilarTaskSource source) {
            this.source = source;
        }

        @Override
        public String name() {
            return "search_similar_tasks";
        }

        @Override
        public Set<String> features() {
            return Set.of("DECOMPOSE");
        }

        @Override
        public void validate(JsonNode args) {
            if (args == null || args.path("title").asText("").isBlank()) {
                throw new AiException(AiErrorCode.SCHEMA_INVALID, "缺少检索标题");
            }
        }

        @Override
        public ToolResult call(JsonNode args, ToolContext ctx) {
            int limit = args.path("limit").asInt(5);
            List<JsonNode> hits = source.search(ctx.user(), args.path("title").asText(), args.path("description").asText(""), limit);
            var array = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
            hits.forEach(array::add);
            var root = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
            root.set("items", array);
            return new ToolResult(root, hits.size(), hits.size() >= limit, null);
        }
    }
}
