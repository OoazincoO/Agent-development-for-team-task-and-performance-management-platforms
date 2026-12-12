package com.teamtask.aiassistant.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.audit.AuditEvent;
import com.teamtask.aiassistant.audit.AuditSink;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.draft.DraftService;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.gateway.GatewayTypes.GatewayCompletion;
import com.teamtask.aiassistant.gateway.GatewayTypes.ModelRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.RepairRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.StreamListener;
import com.teamtask.aiassistant.gateway.GatewayTypes.Violation;
import com.teamtask.aiassistant.gateway.LlmGatewayClient;
import com.teamtask.aiassistant.gateway.LogicalModels;
import com.teamtask.aiassistant.guardrail.Guardrails.DailyRules;
import com.teamtask.aiassistant.guardrail.Guardrails.DecomposeRules;
import com.teamtask.aiassistant.guardrail.Guardrails.InjectionScanner;
import com.teamtask.aiassistant.guardrail.Guardrails.JsonArraySplitter;
import com.teamtask.aiassistant.guardrail.Guardrails.Pseudonymizer;
import com.teamtask.aiassistant.guardrail.Guardrails.PseudonymizerFactory;
import com.teamtask.aiassistant.guardrail.Guardrails.SchemaValidator;
import com.teamtask.aiassistant.prompt.PromptComposer;
import com.teamtask.aiassistant.prompt.PromptComposer.PromptParts;
import com.teamtask.aiassistant.security.DelegationToken;
import com.teamtask.aiassistant.security.OboTokenProvider;
import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.support.Hashes;
import com.teamtask.aiassistant.support.Ids;
import com.teamtask.aiassistant.tool.Tooling.ToolContext;
import com.teamtask.aiassistant.tool.Tooling.ToolExecutor;
import com.teamtask.aiassistant.tool.Tooling.ToolResult;
import com.teamtask.aiassistant.trace.AiTraceSink;
import com.teamtask.aiassistant.trace.TraceSession;
import com.teamtask.aiassistant.web.SseWriter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class AssistantOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AssistantOrchestrator.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final AiProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final OboTokenProvider tokenExchange;
    private final AuditSink audit;
    private final ToolExecutor tools;
    private final PromptComposer prompts;
    private final SchemaValidator schemas;
    private final DecomposeRules decomposeRules;
    private final DailyRules dailyRules;
    private final InjectionScanner injection;
    private final PseudonymizerFactory pseudonyms;
    private final GatewaySessions sessions;
    private final LlmGatewayClient gateway;
    private final RuleTemplates templates;
    private final DraftService drafts;
    private final AiTraceSink traces;
    private final MeterRegistry meters;

    public AssistantOrchestrator(AiProperties properties, ObjectMapper mapper, Clock clock, OboTokenProvider tokenExchange,
                                 ToolExecutor tools, PromptComposer prompts, SchemaValidator schemas,
                                 DecomposeRules decomposeRules, DailyRules dailyRules, InjectionScanner injection,
                                 PseudonymizerFactory pseudonyms, GatewaySessions sessions, LlmGatewayClient gateway,
                                 RuleTemplates templates, DraftService drafts, AiTraceSink traces, AuditSink audit,
                                 MeterRegistry meters) {
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
        this.tokenExchange = tokenExchange;
        this.audit = audit;
        this.tools = tools;
        this.prompts = prompts;
        this.schemas = schemas;
        this.decomposeRules = decomposeRules;
        this.dailyRules = dailyRules;
        this.injection = injection;
        this.pseudonyms = pseudonyms;
        this.sessions = sessions;
        this.gateway = gateway;
        this.templates = templates;
        this.drafts = drafts;
        this.traces = traces;
        this.meters = meters;
    }

    public void split(Long taskId, String title, String description, UserPrincipal user, String scenario, SseWriter sse,
                      String traceId, String subjectToken, String requestId) {
        Instant started = clock.instant();
        Deadline deadline = Deadline.after(clock, properties.getTimeout().getDecompose());
        TraceSession trace = new TraceSession();
        String status = "ERROR";
        try {
            DelegationToken token = tokenExchange.exchange(user, subjectToken, Set.of("task:read"), traceId, Duration.ofMinutes(5));
            ToolContext ctx = new ToolContext(user, token, "DECOMPOSE", trace, scenario, deadline);
            JsonNode task = loadTask(taskId, title, description, user, ctx);
            if (task.path("suppressed").asBoolean(false)) {
                throw new AiException(AiErrorCode.SAMPLE_SUPPRESSED, "样本不足，不展示比例");
            }
            if (textLength(task) < 20) {
                throw new AiException(AiErrorCode.INPUT_TOO_SHORT, "任务标题和描述合计至少 20 个字");
            }
            boolean suspect = injection.suspect(task.toString());
            trace.suspect(suspect);
            JsonNode similar = mapper.createArrayNode();
            if (!suspect) {
                ObjectNode args = mapper.createObjectNode();
                args.put("title", task.path("title").asText(""));
                args.put("description", task.path("description").asText(""));
                args.put("limit", 5);
                ToolResult result = tools.execute("search_similar_tasks", args, ctx);
                similar = result.data().path("items");
            }
            sse.status(Map.of("stage", "retrieval", "references", similar.size()));
            Pseudonymizer mask = pseudonyms.create(task);
            JsonNode maskedTask = mapper.readTree(mask.mask(task.toString()));
            JsonNode maskedSimilar = mapper.readTree(mask.mask(similar.toString()));
            LocalDate today = LocalDate.now(clock);
            LocalDate due = task.hasNonNull("dueDate") ? LocalDate.parse(task.get("dueDate").asText()) : null;
            PromptParts prompt = prompts.decompose(maskedTask.toString(), maskedSimilar, today.toString(),
                    Integer.toString(weekdays(today, due)));
            prepareTrace(trace, "decompose", prompts.versionId("DECOMPOSE"), prompt, taskId(task, taskId));
            List<JsonNode> streamed = new ArrayList<>();
            JsonArraySplitter splitter = new JsonArraySplitter("subtasks");
            AtomicInteger ttft = new AtomicInteger(-1);
            long callStart = System.nanoTime();
            ModelRequest modelRequest = modelRequest("DECOMPOSE", prompts.versionId("DECOMPOSE"),
                    "decompose/output@v1", prompt, token, traceId, scenario, taskId(task, taskId), 0.3, 2000);
            GatewayCompletion completion = sessions.call(modelRequest, deadline.instant(),
                    properties.getTimeout().getIdle(), new StreamListener() {
                        @Override
                        public void onDelta(String text) {
                            if (ttft.compareAndSet(-1, (int) ((System.nanoTime() - callStart) / 1_000_000L))) {
                                trace.ttft(ttft.get());
                            }
                            for (JsonNode item : splitter.feed(text, mapper)) {
                                streamed.add(item);
                                sse.item(decomposeItem(item));
                            }
                        }

                        @Override
                        public void onRepairing() {
                            streamed.clear();
                            sse.repairing();
                        }
                    });
            remember(trace, completion);
            ObjectNode payload;
            List<String> warnings = new ArrayList<>();
            boolean simplified = completion.showSimplified();
            if (completion.ruleTemplate()) {
                payload = templates.decompose(task);
                simplified = true;
                emitDecompose(sse, payload);
            } else {
                payload = parseObject(completion.content());
                if (!schemas.validate(prompts.schemaClasspath("DECOMPOSE"), payload).isEmpty()) {
                    throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动拆解");
                }
                Set<String> allowed = new java.util.HashSet<>();
                similar.forEach(item -> allowed.add(item.path("ref").asText()));
                warnings.addAll(decomposeRules.stripUnknownRefs(payload, allowed));
                Double parentHours = task.hasNonNull("estimateHours") ? task.get("estimateHours").asDouble() : null;
                warnings.addAll(decomposeRules.hourWarnings(payload, parentHours));
                List<Violation> violations = decomposeRules.check(payload, task.path("priority").asText(null));
                if (!violations.isEmpty()) {
                    payload = repair("DECOMPOSE", completion, violations, token, traceId, scenario, trace, sse, deadline);
                    warnings.addAll(decomposeRules.stripUnknownRefs(payload, allowed));
                    if (!decomposeRules.check(payload, task.path("priority").asText(null)).isEmpty()
                            || !schemas.validate(prompts.schemaClasspath("DECOMPOSE"), payload).isEmpty()) {
                        throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动拆解");
                    }
                    emitDecompose(sse, payload);
                } else if (completion.repairingSeen() || streamed.isEmpty()) {
                    emitDecompose(sse, payload);
                }
            }
            payload = (ObjectNode) mapper.readTree(mask.restore(payload.toString()));
            long draftId = saveDraft(user, "DECOMPOSE", "TASK", taskId(task, taskId), payload, warnings,
                    "decompose/output@v1", prompts.versionId("DECOMPOSE"), trace, traceId, null);
            finishOk(trace, draftId, "PENDING");
            traces.save(user, traceId, "DECOMPOSE", trace, started, clock.instant());
            sse.done(done(draftId, traceId, referenceIds(payload), warnings, simplified, trace.degradeReason()));
            status = "OK";
        } catch (AiException ex) {
            fail(user, traceId, requestId, "DECOMPOSE", trace, started, sse, ex);
            status = ex.code().name();
        } catch (Exception ex) {
            log.warn("decompose failed: {}", ex.getClass().getSimpleName());
            fail(user, traceId, requestId, "DECOMPOSE", trace, started, sse,
                    new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "生成失败，请稍后重试或手动拆解"));
            status = "ERROR";
        } finally {
            meters.counter("ai.requests", "feature", "DECOMPOSE", "status", status).increment();
            recordTtft("DECOMPOSE", trace);
        }
    }

    public void daily(String reportDate, UserPrincipal user, String scenario, SseWriter sse, String traceId,
                      String subjectToken, String requestId) {
        Instant started = clock.instant();
        Deadline deadline = Deadline.after(clock, properties.getTimeout().getDaily());
        TraceSession trace = new TraceSession();
        String status = "ERROR";
        try {
            LocalDate date = reportDate == null || reportDate.isBlank()
                    ? LocalDate.now(clock) : LocalDate.parse(reportDate);
            DelegationToken token = tokenExchange.exchange(user, subjectToken, Set.of("task:read", "report:read"), traceId, Duration.ofMinutes(5));
            ToolContext ctx = new ToolContext(user, token, "DAILY_REPORT", trace, scenario, deadline);
            ObjectNode search = mapper.createObjectNode().put("status", "IN_PROGRESS");
            tools.execute("search_tasks", search, ctx);
            ObjectNode activityArgs = mapper.createObjectNode().put("date", date.toString());
            JsonNode activity = tools.execute("get_my_day_activity", activityArgs, ctx).data();
            if (activity.path("suppressed").asBoolean(false)) {
                throw new AiException(AiErrorCode.SAMPLE_SUPPRESSED, "样本不足，不展示比例");
            }
            sse.status(Map.of("stage", "retrieval", "references", activity.path("activities").size()));
            ObjectNode payload;
            List<String> warnings = new ArrayList<>();
            boolean simplified = false;
            if (activity.path("activities").isEmpty()) {
                payload = templates.daily(activity);
                trace.prompt("daily_report", prompts.versionId("DAILY_REPORT"));
                trace.models(LogicalModels.CHAT, null, LogicalModels.CHAT, null);
            } else {
                Pseudonymizer mask = pseudonyms.create(activity);
                JsonNode masked = mapper.readTree(mask.mask(activity.toString()));
                PromptParts prompt = prompts.daily(masked.toString(), date.toString());
                prepareTrace(trace, "daily_report", prompts.versionId("DAILY_REPORT"), prompt, null);
                long callStart = System.nanoTime();
                ModelRequest modelRequest = modelRequest("DAILY_REPORT", prompts.versionId("DAILY_REPORT"),
                        "daily_report/output@v1", prompt, token, traceId, scenario, null, 0.2, 1000);
                GatewayCompletion completion = sessions.call(modelRequest, deadline.instant(),
                        properties.getTimeout().getIdle(), new StreamListener() {
                            @Override
                            public void onDelta(String text) {
                                trace.ttft((int) ((System.nanoTime() - callStart) / 1_000_000L));
                            }

                            @Override
                            public void onRepairing() {
                                sse.repairing();
                            }
                        });
                remember(trace, completion);
                simplified = completion.showSimplified();
                if (completion.ruleTemplate()) {
                    payload = templates.daily(activity);
                    simplified = true;
                } else {
                    payload = parseObject(completion.content());
                    if (!schemas.validate(prompts.schemaClasspath("DAILY_REPORT"), payload).isEmpty()) {
                        throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动填写");
                    }
                    List<Violation> violations = dailyRules.check(payload, activity);
                    if (!violations.isEmpty()) {
                        payload = repair("DAILY_REPORT", completion, violations, token, traceId, scenario, trace, sse, deadline);
                        if (!dailyRules.check(payload, activity).isEmpty()
                                || !schemas.validate(prompts.schemaClasspath("DAILY_REPORT"), payload).isEmpty()) {
                            throw new AiException(AiErrorCode.UNGROUNDED_NUMBER, "生成结果包含无法核对的数字，请手动填写");
                        }
                    }
                    payload = (ObjectNode) mapper.readTree(mask.restore(payload.toString()));
                }
            }
            emitDaily(sse, payload);
            long draftId = saveDraft(user, "DAILY_REPORT", "DAILY_REPORT", null, payload, warnings,
                    "daily_report/output@v1", prompts.versionId("DAILY_REPORT"), trace, traceId, date);
            finishOk(trace, draftId, "PENDING");
            traces.save(user, traceId, "DAILY_REPORT", trace, started, clock.instant());
            sse.done(done(draftId, traceId, List.of(), warnings, simplified, trace.degradeReason()));
            status = "OK";
        } catch (AiException ex) {
            fail(user, traceId, requestId, "DAILY_REPORT", trace, started, sse, ex);
            status = ex.code().name();
        } catch (java.time.format.DateTimeParseException ex) {
            fail(user, traceId, requestId, "DAILY_REPORT", trace, started, sse,
                    new AiException(AiErrorCode.BAD_REQUEST, "日期格式应为 yyyy-MM-dd"));
            status = "BAD_REQUEST";
        } catch (Exception ex) {
            log.warn("daily failed: {}", ex.getClass().getSimpleName());
            fail(user, traceId, requestId, "DAILY_REPORT", trace, started, sse,
                    new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "生成失败，请稍后重试或手动填写"));
            status = "ERROR";
        } finally {
            meters.counter("ai.requests", "feature", "DAILY_REPORT", "status", status).increment();
            recordTtft("DAILY_REPORT", trace);
        }
    }

    private ObjectNode repair(String feature, GatewayCompletion completion, List<Violation> violations,
                              DelegationToken token, String traceId, String scenario, TraceSession trace, SseWriter sse,
                              Deadline deadline) {
        if (completion.repairRetries() >= 1) {
            throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动处理");
        }
        Duration left = deadline.remaining();
        sse.repairing();
        trace.repair(1, "BUSINESS_RULE");
        RepairRequest request = new RepairRequest(
                completion.gatewayRequestId(), traceId, feature, violations, token,
                trace.promptVersion(), scenario, left);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        GatewayCompletion repaired;
        try {
            Future<GatewayCompletion> future = executor.submit(() -> gateway.repair(request));
            repaired = future.get(Math.max(1, left.toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            throw new AiException(AiErrorCode.TIMEOUT_TOTAL, "生成超时，请稍后重试或手动处理");
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof AiException ai) {
                throw ai;
            }
            throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动处理");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AiException(AiErrorCode.TIMEOUT_TOTAL, "生成超时，请稍后重试或手动处理");
        } finally {
            executor.shutdownNow();
        }
        remember(trace, repaired);
        trace.repair(1, repaired.repairKind() == null ? "BUSINESS_RULE" : repaired.repairKind());
        ObjectNode node = parseObject(repaired.content());
        trace.llmCall();
        return node;
    }

    private JsonNode loadTask(Long taskId, String title, String description, UserPrincipal user, ToolContext ctx) {
        if (taskId != null) {
            ObjectNode args = mapper.createObjectNode().put("taskId", taskId);
            return tools.execute("get_task", args, ctx).data();
        }
        ObjectNode task = mapper.createObjectNode();
        task.put("title", title == null ? "" : title);
        task.put("description", description == null ? "" : description);
        task.put("priority", "P2");
        task.put("assigneeName", user.name());
        return task;
    }

    private long saveDraft(UserPrincipal user, String feature, String targetType, Long targetId, ObjectNode payload,
                           List<String> warnings, String schema, String promptVersion, TraceSession trace,
                           String traceId, LocalDate reportDate) {
        ObjectNode envelope = mapper.createObjectNode();
        envelope.set("payload", payload);
        ArrayNode warningNode = envelope.putArray("warnings");
        warnings.forEach(warningNode::add);
        if (targetId != null) {
            envelope.put("parentTaskId", targetId);
        }
        if (reportDate != null) {
            envelope.put("reportDate", reportDate.toString());
        }
        String model = trace.modelFinal() == null ? trace.logicalModel() : trace.modelFinal();
        return drafts.create(user, feature, targetType, targetId, envelope, schema, promptVersion, model, traceId,
                trace.repairRetries(), trace.degradeReason());
    }

    private void prepareTrace(TraceSession trace, String promptId, String version, PromptParts prompt, Long taskId) {
        trace.prompt(promptId, version);
        trace.inputHash(Hashes.sha256(prompt.system() + "\n" + prompt.user()));
        trace.bizTask(taskId);
        trace.models(LogicalModels.CHAT, null, LogicalModels.CHAT, null);
    }

    private ModelRequest modelRequest(String feature, String version, String schema, PromptParts prompt,
                                      DelegationToken token, String traceId, String scenario, Long taskId,
                                      double temperature, int maxTokens) {
        return new ModelRequest(feature, LogicalModels.CHAT, schema, version, prompt.system(), prompt.user(),
                prompt.untrustedBlocks(), taskId, token, traceId, scenario, temperature, maxTokens, new AtomicBoolean());
    }

    private void remember(TraceSession trace, GatewayCompletion completion) {
        trace.llmCall();
        trace.models(LogicalModels.CHAT, completion.logicalModel(), completion.logicalModel(), completion.modelConfigVersion());
        if (completion.repairRetries() > 0) {
            trace.repair(completion.repairRetries(), completion.repairKind());
        }
        if (completion.degradeReason() != null || completion.ruleTemplate()) {
            String reason = completion.degradeReason() == null ? "MODEL_UNAVAILABLE" : completion.degradeReason();
            trace.degrade(reason, completion.degradeTier(), completion.showSimplified() || completion.ruleTemplate());
        }
        trace.replay(completion.replay());
        int input = completion.cacheHitTokens() + completion.cacheMissTokens();
        trace.usage(input, completion.outputTokens(), completion.cacheHitTokens(), completion.cacheMissTokens(), completion.cost());
        if (completion.ttftMs() != null) {
            trace.ttft(completion.ttftMs());
        }
        trace.span(new TraceSession.Span(Ids.spanId(), "llm.chat", "llm", null, null, 200, null, "OK", null,
                0, completion.gatewayRequestId(), completion.logicalModel(), input, completion.outputTokens(),
                completion.cost(), completion.cacheHit()));
    }

    private void finishOk(TraceSession trace, long draftId, String outcome) {
        trace.finish("OK", null, null, draftId, outcome, null);
        meters.counter("ai.draft.outcome", "feature", trace.promptId() == null ? "unknown" : trace.promptId(), "outcome", outcome).increment();
    }

    private void fail(UserPrincipal user, String traceId, String requestId, String feature, TraceSession trace, Instant started, SseWriter sse, AiException ex) {
        String timeout = ex.code().name().startsWith("TIMEOUT_") ? ex.code().name().substring("TIMEOUT_".length()).toLowerCase() : null;
        trace.finish("ERROR", ex.code().name(), timeout, null, "NA", null);
        try {
            traces.save(user, traceId, feature, trace, started, clock.instant());
        } catch (Exception saveEx) {
            log.warn("trace save failed: {}", saveEx.getClass().getSimpleName());
        }
        if (ex.code() == AiErrorCode.FORBIDDEN_SCOPE || ex.code() == AiErrorCode.PERSONAL_ACCESS_REQUIRED) {
            try {
                audit.append(new AuditEvent(user.tenantId(), Ids.snowflake(), "ai.access.denied", "DENIED",
                        user.userId(), null, traceId, requestId == null ? traceId : requestId, user.userId(),
                        user.dataScope(), "{\"code\":\"" + ex.code().name() + "\"}"));
            } catch (RuntimeException auditEx) {
                log.error("audit append failed request_id={}", requestId == null ? traceId : requestId);
            }
        }
        sse.error(ex.code().name(), ex.getMessage(), traceId);
    }

    private void emitDecompose(SseWriter sse, JsonNode payload) {
        for (JsonNode item : payload.path("subtasks")) {
            sse.item(decomposeItem(item));
        }
    }

    private void emitDaily(SseWriter sse, JsonNode payload) {
        emitSection(sse, "done", payload.path("done"));
        emitSection(sse, "inProgress", payload.path("inProgress"));
        emitSection(sse, "blockers", payload.path("blockers"));
        emitSection(sse, "planTomorrow", payload.path("planTomorrow"));
    }

    private void emitSection(SseWriter sse, String section, JsonNode array) {
        int index = 0;
        for (JsonNode item : array) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("section", section);
            data.put("index", index++);
            if (item.has("text")) {
                data.put("text", item.get("text").asText());
            }
            if (item.has("refs")) {
                data.put("refs", mapper.convertValue(item.get("refs"), List.class));
            }
            if (item.has("taskRef")) {
                data.put("taskRef", item.get("taskRef").asText());
            }
            sse.item(data);
        }
    }

    private Map<String, Object> decomposeItem(JsonNode item) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("index", item.path("index").asInt());
        data.put("title", item.path("title").asText());
        if (item.has("estimateHours")) {
            data.put("estimateHours", item.get("estimateHours").numberValue());
        }
        data.put("priority", item.path("priority").asText());
        data.put("dependsOn", mapper.convertValue(item.path("dependsOn"), List.class));
        return data;
    }

    private Map<String, Object> done(long draftId, String traceId, List<Long> references, List<String> warnings,
                                     boolean simplified, String reason) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("draftId", Long.toString(draftId));
        data.put("traceId", traceId);
        data.put("references", references);
        if (!warnings.isEmpty()) {
            data.put("warnings", warnings);
        }
        if (simplified) {
            data.put("mode", "SIMPLIFIED");
            data.put("degradeReason", reason == null ? "MODEL_UNAVAILABLE" : reason);
        }
        return data;
    }

    private ObjectNode parseObject(String content) {
        try {
            JsonNode node = mapper.readTree(content);
            if (node instanceof ObjectNode object) {
                return object;
            }
        } catch (Exception ignored) {
            // 落到统一的校验失败。
        }
        throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动处理");
    }

    private static List<Long> referenceIds(JsonNode payload) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode ref : payload.path("references")) {
            String text = ref.asText("");
            if (text.startsWith("T-")) {
                ids.add(Long.parseLong(text.substring(2)));
            }
        }
        return ids;
    }

    private static Long taskId(JsonNode task, Long requested) {
        if (task.hasNonNull("id")) {
            return task.get("id").asLong();
        }
        return requested;
    }

    private static int textLength(JsonNode task) {
        return task.path("title").asText("").length() + task.path("description").asText("").length();
    }

    private static int weekdays(LocalDate today, LocalDate due) {
        if (due == null || !due.isAfter(today)) {
            return 0;
        }
        int count = 0;
        LocalDate cursor = today;
        for (int guard = 0; cursor.isBefore(due) && guard < 366; guard++) {
            DayOfWeek day = cursor.getDayOfWeek();
            if (day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY) {
                count++;
            }
            cursor = cursor.plusDays(1);
        }
        return count;
    }

    private void recordTtft(String feature, TraceSession trace) {
        if (trace.ttftMs() != null) {
            Timer.builder("ai.ttft").tag("feature", feature).register(meters)
                    .record(Duration.ofMillis(trace.ttftMs()));
        }
    }
}
