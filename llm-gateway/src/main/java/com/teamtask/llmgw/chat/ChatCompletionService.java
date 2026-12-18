package com.teamtask.llmgw.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.llmgw.config.Hashes;
import com.teamtask.llmgw.config.ModelRouter;
import com.teamtask.llmgw.config.Models;
import com.teamtask.llmgw.config.RouteHop;
import com.teamtask.llmgw.config.RoutePlan;
import com.teamtask.llmgw.config.RuntimeSettings;
import com.teamtask.llmgw.credential.ModelCredential;
import com.teamtask.llmgw.credential.ModelCredentialRepository;
import com.teamtask.llmgw.credential.UpstreamHealth;
import com.teamtask.llmgw.provider.ChatMessage;
import com.teamtask.llmgw.provider.ChatProvider;
import com.teamtask.llmgw.provider.ChatProviderResolver;
import com.teamtask.llmgw.provider.MockChatProvider;
import com.teamtask.llmgw.provider.ProviderChatRequest;
import com.teamtask.llmgw.provider.ProviderResult;
import com.teamtask.llmgw.provider.UpstreamCallException;
import com.teamtask.llmgw.usage.LlmUsageRecord;
import com.teamtask.llmgw.usage.LlmUsageStore;
import com.teamtask.llmgw.usage.PriceBands;
import com.teamtask.llmgw.usage.UsageDraft;
import com.teamtask.llmgw.web.Caller;
import com.teamtask.llmgw.web.GatewayException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class ChatCompletionService {

    static final String REPAIR_INSTRUCTION_SUFFIX = "。请只输出修正后的完整 json。";

    private final ModelRouter router;
    private final ChatProviderResolver providers;
    private final DegradationChain degradation;
    private final RepairBudget repairs;
    private final ChatSessionStore sessions;
    private final LlmUsageStore usageStore;
    private final ModelCredentialRepository credentials;
    private final UpstreamHealth upstreamHealth;
    private final RuntimeSettings settings;
    private final ObjectMapper json;
    private final Clock clock;

    public ChatCompletionService(ModelRouter router, ChatProviderResolver providers, DegradationChain degradation,
                                 RepairBudget repairs, ChatSessionStore sessions, LlmUsageStore usageStore,
                                 ModelCredentialRepository credentials, UpstreamHealth upstreamHealth,
                                 RuntimeSettings settings, ObjectMapper json, Clock clock) {
        this.router = router;
        this.providers = providers;
        this.degradation = degradation;
        this.repairs = repairs;
        this.sessions = sessions;
        this.usageStore = usageStore;
        this.credentials = credentials;
        this.upstreamHealth = upstreamHealth;
        this.settings = settings;
        this.json = json;
        this.clock = clock;
    }

    public CompletionOutcome complete(Caller caller, String model, List<ChatMessage> messages, boolean stream,
                                      Double temperature, Integer maxTokens, String schemaId, boolean expectJson) {
        RoutePlan plan = router.resolve(model, caller.feature());
        return completeResolved(caller, plan, messages, stream, temperature, maxTokens, schemaId, expectJson);
    }

    private CompletionOutcome completeResolved(Caller caller, RoutePlan plan, List<ChatMessage> messages, boolean stream,
                                               Double temperature, Integer maxTokens, String schemaId, boolean expectJson) {
        Instant started = clock.instant();
        long startedNanos = System.nanoTime();
        rejectIdentity(caller, plan, started, startedNanos);
        Optional<String> blocked = chargeable() ? upstreamHealth.blocked() : Optional.empty();
        if (blocked.isPresent()) {
            throw blocked(caller, plan, blocked.get(), started, startedNanos, messages);
        }
        double temp = temperature == null ? plan.temperature() : temperature;
        int limit = maxTokens == null ? plan.maxTokens() : Math.min(maxTokens, plan.maxTokens());
        ChatProvider provider = providers.current();
        ChainResult chain;
        try {
            chain = degradation.execute(plan, (hop, attempt) -> {
                try {
                    ProviderResult result = provider.complete(request(caller, hop, messages, temp, limit, expectJson));
                    return AttemptResult.ok(hop, result);
                } catch (UpstreamCallException ex) {
                    return AttemptResult.fail(hop, ex);
                }
            });
        } catch (GatewayException ex) {
            record(caller, plan, plan.primary(), null, 1, started, startedNanos, messages, 0, null, null, false,
                    ex.getDegradeReason(), ex.getCode(), "ERROR", true);
            if ("KEY_REVOKED".equals(ex.getDegradeReason())) {
                upstreamHealth.block("KEY_REVOKED");
            }
            throw ex;
        }
        if (!chain.success()) {
            rememberUpstreamFailure(caller.tenantId(), chain);
            String code = chain.error() == null ? "ALL_UPSTREAM_FAILED" : chain.error().errorCode();
            int http = chain.error() == null ? 502 : chain.error().httpStatus();
            record(caller, plan, chain.hop(), chain.result(), chain.attemptCount(), started, startedNanos, messages,
                    0, null, null, false, chain.degradeReason(), code, "ERROR", true);
            throw new GatewayException(http, code, failureMessage(code), chain.degradeReason(), Map.of());
        }
        ProviderResult produced = chain.result();
        RouteHop hop = chain.hop();
        int attempts = chain.attemptCount();
        int repairCount = 0;
        String repairKind = null;
        Boolean schemaValid = null;
        boolean streamRepairing = false;
        List<ChatMessage> transcript = new ArrayList<>(messages);
        if (schemaId != null) {
            schemaValid = jsonObject(produced.content());
            if (!schemaValid) {
                String budgetKey = budgetKey(caller, caller.feature());
                if (!repairs.tryAcquire(budgetKey, plan.repairLimit())) {
                    record(caller, plan, hop, produced, attempts, started, startedNanos, messages,
                            repairs.used(budgetKey), "SCHEMA", false, stream, "RETRY_EXHAUSTED",
                            "REPAIR_EXHAUSTED", "ERROR", true);
                    throw new GatewayException(422, "REPAIR_EXHAUSTED", "修复次数已用尽");
                }
                repairCount = 1;
                repairKind = "SCHEMA";
                streamRepairing = stream;
                transcript.add(new ChatMessage("assistant", produced.content()));
                transcript.add(new ChatMessage("user", repairInstruction(List.of("SCHEMA_INVALID: content"))));
                produced = provider.complete(request(caller, hop, transcript, temp, limit, true));
                attempts += 1;
                schemaValid = jsonObject(produced.content());
                if (!schemaValid) {
                    record(caller, plan, hop, produced, attempts, started, startedNanos, messages,
                            repairCount, repairKind, false, streamRepairing, chain.degradeReason(),
                            "SCHEMA_INVALID", "ERROR", chain.degradeReason() != null);
                    throw new GatewayException(422, "SCHEMA_INVALID", "修复后仍未通过输出校验");
                }
            }
        }
        String budgetKey = budgetKey(caller, caller.feature());
        sessions.save(new ChatSession(caller.requestId(), budgetKey, caller.feature(), caller.tenantId(), caller.deptId(),
                caller.userId(), caller.traceId(), caller.promptId(), caller.promptVersion(), caller.userAction(),
                caller.sensitivity(), caller.trigger(),
                new RouteSnapshot(plan.primary().logicalModel(), hop.logicalModel(), hop.actualModel(), hop.thinkingEnabled(),
                        hop.reasoningEffort(), temp, limit, plan.modelConfigVersion()),
                List.copyOf(transcript), produced.content(), expectJson || schemaId != null, plan.repairLimit()));
        record(caller, plan, hop, produced, attempts, started, startedNanos, messages, repairCount, repairKind,
                schemaValid, streamRepairing, chain.degradeReason(), null, "OK", chain.degradeReason() != null);
        return new CompletionOutcome(caller.requestId(), produced.content(), hop.logicalModel(), hop.headerValue(),
                chain.degradeReason(), providers.usageCallMode(), plan.modelConfigVersion(), repairCount, streamRepairing,
                produced.cacheHitTokens(), produced.cacheMissTokens(), produced.outputTokens());
    }

    public CompletionOutcome repair(Caller caller, String originalRequestId, String repairKind, List<String> errors, boolean stream) {
        Instant started = clock.instant();
        long startedNanos = System.nanoTime();
        if (errors == null || errors.isEmpty()) {
            throw new GatewayException(400, "REPAIR_ERRORS_REQUIRED", "至少提供一条修复错误");
        }
        if (errors.size() > 5) {
            throw new GatewayException(400, "TOO_MANY_REPAIR_ERRORS", "修复错误最多 5 条");
        }
        String kind = repairKind == null || repairKind.isBlank() ? "BUSINESS_RULE" : repairKind;
        if (!"BUSINESS_RULE".equals(kind) && !"SCHEMA".equals(kind)) {
            throw new GatewayException(400, "REPAIR_KIND_INVALID", "repair_kind 只能是 SCHEMA 或 BUSINESS_RULE");
        }
        ChatSession session = sessions.get(originalRequestId);
        if (session == null) {
            throw new GatewayException(404, "REQUEST_NOT_FOUND", "找不到原始网关请求");
        }
        if (!repairs.tryAcquire(session.budgetKey(), session.repairLimit())) {
            RouteHop hop = new RouteHop(session.route().logicalModel(), session.route().actualModel(),
                    session.route().thinking(), session.route().reasoningEffort());
            recordSession(caller, session, hop, null, 1, started, startedNanos, repairs.used(session.budgetKey()),
                    kind, false, false, null, "REPAIR_EXHAUSTED", "ERROR", false);
            throw new GatewayException(422, "REPAIR_EXHAUSTED", "修复次数已用尽");
        }
        List<ChatMessage> transcript = new ArrayList<>(session.messages());
        if (transcript.stream().noneMatch(message -> "assistant".equals(message.role()) && session.lastContent().equals(message.content()))) {
            transcript.add(new ChatMessage("assistant", session.lastContent()));
        }
        transcript.add(new ChatMessage("user", repairInstruction(errors)));
        RouteHop hop = new RouteHop(session.route().logicalModel(), session.route().actualModel(),
                session.route().thinking(), session.route().reasoningEffort());
        ProviderResult produced;
        try {
            produced = providers.current().complete(request(caller, hop, transcript, session.route().temperature(),
                    session.route().maxTokens(), true));
        } catch (UpstreamCallException ex) {
            recordSession(caller, session, hop, null, 1, started, startedNanos, 1, kind, false, stream,
                    ex.degradeReason(), ex.errorCode(), "ERROR", true);
            throw new GatewayException(ex.httpStatus(), ex.errorCode(), failureMessage(ex.errorCode()), ex.degradeReason(), Map.of());
        }
        boolean valid = jsonObject(produced.content());
        if (!valid) {
            recordSession(caller, session, hop, produced, 1, started, startedNanos, 1, kind, false, stream,
                    null, "SCHEMA_INVALID", "ERROR", false);
            throw new GatewayException(422, "SCHEMA_INVALID", "修复后仍未通过输出校验");
        }
        sessions.save(new ChatSession(session.gatewayRequestId(), session.budgetKey(), session.feature(), session.tenantId(),
                session.deptId(), session.userId(), session.traceId(), session.promptId(), session.promptVersion(),
                session.userAction(), session.sensitivity(), session.trigger(), session.route(), List.copyOf(transcript),
                produced.content(), true, session.repairLimit()));
        recordSession(caller, session, hop, produced, 1, started, startedNanos, 1, kind, true, stream, null, null, "OK", false);
        return new CompletionOutcome(caller.requestId(), produced.content(), hop.logicalModel(), hop.headerValue(),
                null, providers.usageCallMode(), session.route().configVersion(), 1, stream,
                produced.cacheHitTokens(), produced.cacheMissTokens(), produced.outputTokens());
    }

    private void rejectIdentity(Caller caller, RoutePlan plan, Instant started, long startedNanos) {
        if (caller.identityMismatch()) {
            record(caller, plan, plan.primary(), null, 0, started, startedNanos, List.of(), 0, null, null, false,
                    null, "IDENTITY_MISMATCH", "REJECTED", false);
            throw new GatewayException(400, "IDENTITY_MISMATCH", "租户或部门与令牌不一致");
        }
        if (caller.triggerForbidden()) {
            record(caller, plan, plan.primary(), null, 0, started, startedNanos, List.of(), 0, null, null, false,
                    null, "TRIGGER_NOT_ALLOWED", "REJECTED", false);
            throw new GatewayException(403, "TRIGGER_NOT_ALLOWED", "用户令牌不能声明定时或事件触发");
        }
    }

    private GatewayException blocked(Caller caller, RoutePlan plan, String reason, Instant started, long startedNanos,
                                     List<ChatMessage> messages) {
        String code = switch (reason) {
            case "UPSTREAM_AUTH" -> "UPSTREAM_AUTH_FAILED";
            case "UPSTREAM_BALANCE" -> "UPSTREAM_BALANCE_INSUFFICIENT";
            case "KEY_REVOKED" -> "MODEL_KEY_REVOKED";
            default -> "ALL_UPSTREAM_FAILED";
        };
        record(caller, plan, plan.primary(), null, 0, started, startedNanos, messages, 0, null, null, false,
                reason, code, "ERROR", true);
        return new GatewayException(503, code, failureMessage(code), reason, Map.of());
    }

    private void rememberUpstreamFailure(long tenantId, ChainResult chain) {
        Integer status = chain.upstreamStatus();
        if (status == null) {
            return;
        }
        if (status == 401) {
            upstreamHealth.block("UPSTREAM_AUTH");
        } else if (status == 402) {
            upstreamHealth.block("UPSTREAM_BALANCE");
        }
        credentials.resolve(tenantId).ifPresent(found -> {
            if (status == 401) {
                credentials.markStatus(found.id(), "INVALID");
            } else if (status == 402) {
                credentials.markStatus(found.id(), "NO_BALANCE");
            }
        });
    }

    private void record(Caller caller, RoutePlan plan, RouteHop hop, ProviderResult result, int attempts,
                        Instant started, long startedNanos, List<ChatMessage> messages, int repairRetries, String repairKind,
                        Boolean schemaValid, boolean streamRepairing, String degradeReason, String errorCode,
                        String status, boolean degraded) {
        boolean failedTemplate = !"OK".equals(status);
        String logical = failedTemplate ? Models.RULE_TEMPLATE : hop.logicalModel();
        String actual = failedTemplate ? null : hop.actualModel();
        String thinking = failedTemplate ? null : hop.thinkingMode();
        int hit = result == null ? 0 : result.cacheHitTokens();
        int miss = result == null ? 0 : result.cacheMissTokens();
        int output = result == null ? 0 : result.outputTokens();
        Integer reasoning = result == null ? null : result.reasoningTokens();
        boolean reasoningContent = result != null && result.reasoningContentReturned();
        boolean estimated = result != null && result.tokenEstimated();
        String callMode = providers.usageCallMode();
        BigDecimal cost = charged(callMode)
                ? PriceBands.cost(actual, PriceBands.of(started), hit, miss, output)
                : BigDecimal.ZERO.setScale(6);
        Optional<ModelCredential> credential = credentials.resolve(caller.tenantId());
        UsageDraft draft = new UsageDraft()
                .request(caller.requestId(), caller.tenantId(), caller.deptId(), caller.userId(), caller.traceId(), caller.feature())
                .prompt(caller.promptId(), caller.promptVersion())
                .models(plan.primary().logicalModel(), logical, actual, thinking, plan.modelConfigVersion())
                .credential(credential.map(ModelCredential::id).orElse(null), credential.map(ModelCredential::platformDefault).orElse(null))
                .call(callMode, PriceBands.of(started), caller.trigger(), caller.userAction(), quotaPool(caller.trigger()))
                .tokens(hit, miss, output, reasoning, reasoningContent, estimated)
                .repair(repairRetries, repairKind, schemaValid, streamRepairing)
                .outcome(attempts, cacheable(caller), degraded, degradeReason, null, cost, status, errorCode,
                        inputHash(messages), (int) ((System.nanoTime() - startedNanos) / 1_000_000), started);
        if (result == null && degradeReason != null && degradeReason.startsWith("UPSTREAM")) {
            draft.outcome(attempts, cacheable(caller), degraded, degradeReason, upstreamCode(degradeReason), cost, status,
                    errorCode, inputHash(messages), (int) ((System.nanoTime() - startedNanos) / 1_000_000), started);
        }
        usageStore.insert(draft.build());
    }

    private void recordSession(Caller caller, ChatSession session, RouteHop hop, ProviderResult result, int attempts,
                               Instant started, long startedNanos, int repairRetries, String repairKind, Boolean schemaValid,
                               boolean streamRepairing, String degradeReason, String errorCode, String status, boolean degraded) {
        Caller scoped = caller.withFeature(session.feature(), session.tenantId(), session.deptId(), session.userId(),
                session.traceId(), session.promptId(), session.promptVersion(), session.userAction(), session.sensitivity(),
                session.trigger());
        RoutePlan synthetic = new RoutePlan(new RouteHop(session.route().requestedLogical(), session.route().actualModel(),
                session.route().thinking(), session.route().reasoningEffort()), hop, session.repairLimit(),
                session.route().temperature(), session.route().maxTokens(), 1, session.route().configVersion());
        record(scoped, synthetic, hop, result, attempts, started, startedNanos, session.messages(), repairRetries,
                repairKind, schemaValid, streamRepairing, degradeReason, errorCode, status, degraded);
    }

    private static Integer upstreamCode(String degradeReason) {
        return switch (degradeReason) {
            case "UPSTREAM_AUTH" -> 401;
            case "UPSTREAM_BALANCE" -> 402;
            default -> null;
        };
    }

    private ProviderChatRequest request(Caller caller, RouteHop hop, List<ChatMessage> messages, double temperature,
                                        int maxTokens, boolean expectJson) {
        boolean thinking = Models.CHAT.equals(hop.logicalModel()) ? false : hop.thinkingEnabled();
        return new ProviderChatRequest(caller.tenantId(), caller.feature(), hop.logicalModel(), hop.actualModel(),
                thinking, thinking ? hop.reasoningEffort() : null, messages, temperature, maxTokens, expectJson);
    }

    private boolean jsonObject(String content) {
        if (content == null || content.isBlank()) {
            return false;
        }
        try {
            JsonNode node = json.readTree(content.trim());
            return node.isObject();
        } catch (Exception ex) {
            return false;
        }
    }

    private static String repairInstruction(List<String> errors) {
        return "上面的 json 不符合要求：" + String.join("；", errors) + REPAIR_INSTRUCTION_SUFFIX;
    }

    private static String budgetKey(Caller caller, String feature) {
        String trace = caller.traceId() == null ? caller.requestId() : caller.traceId();
        return trace + "|" + feature;
    }

    private boolean chargeable() {
        String mode = providers.usageCallMode();
        return "LIVE".equals(mode) || "RECORD".equals(mode);
    }

    private static boolean charged(String callMode) {
        return "LIVE".equals(callMode) || "RECORD".equals(callMode);
    }

    private static boolean cacheable(Caller caller) {
        if ("PERFORMANCE".equals(caller.sensitivity())) {
            return false;
        }
        return !("NLQ".equals(caller.feature()) || "EFFICIENCY_REPORT".equals(caller.feature()) || "EVAL".equals(caller.feature()));
    }

    private static String quotaPool(String trigger) {
        return "SCHEDULE".equals(trigger) || "EVENT".equals(trigger) ? "SCHEDULED" : "MANUAL";
    }

    private static String inputHash(List<ChatMessage> messages) {
        StringBuilder raw = new StringBuilder();
        for (ChatMessage message : messages) {
            raw.append(message.role()).append(':').append(message.content()).append('\n');
        }
        return Hashes.sha256(raw.toString());
    }

    private static String failureMessage(String code) {
        return switch (code) {
            case "UPSTREAM_AUTH_FAILED" -> "上游认证失败，已停止重试并降级为规则模板";
            case "UPSTREAM_BALANCE_INSUFFICIENT" -> "上游余额不足，已停止重试并降级为规则模板";
            case "MODEL_KEY_REVOKED" -> "模型凭证已吊销，已降级为规则模板";
            case "UPSTREAM_BAD_REQUEST" -> "上游拒绝了请求参数";
            case "REPAIR_EXHAUSTED" -> "修复次数已用尽";
            case "SCHEMA_INVALID" -> "修复后仍未通过输出校验";
            default -> "上游调用失败，已降级为规则模板";
        };
    }
}