package com.teamtask.aiassistant.draft;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.business.BusinessPorts.BusinessWriteClient;
import com.teamtask.aiassistant.business.BusinessPorts.CommitResult;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.security.DelegationToken;
import com.teamtask.aiassistant.security.TokenExchange;
import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.support.Ids;
import com.teamtask.aiassistant.tenant.TenantContext;
import com.teamtask.aiassistant.trace.TraceStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DraftService {

    private final DraftRepository repository;
    private final DraftCipher cipher;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final TokenExchange tokenExchange;
    private final BusinessWriteClient business;
    private final TraceStore traces;

    public DraftService(DraftRepository repository, DraftCipher cipher, ObjectMapper mapper, Clock clock,
                        TokenExchange tokenExchange, BusinessWriteClient business, TraceStore traces) {
        this.repository = repository;
        this.cipher = cipher;
        this.mapper = mapper;
        this.clock = clock;
        this.tokenExchange = tokenExchange;
        this.business = business;
        this.traces = traces;
    }

    @Transactional
    public long create(UserPrincipal user, String feature, String targetType, Long targetId, JsonNode envelope,
                       String schemaVer, String promptVersion, String model, String traceId,
                       int repairRetries, String degradeReason) {
        TenantContext.set(user.tenantId());
        long id = Ids.snowflake();
        OffsetDateTime now = OffsetDateTime.now(clock);
        JsonNode warnings = envelope.path("warnings").isArray() ? envelope.get("warnings") : mapper.createArrayNode();
        DraftRecord record = new DraftRecord(
                user.tenantId(), id, feature, user.userId(), targetType, targetId,
                cipher.seal(envelope), schemaVer, promptVersion, model, traceId, "PENDING",
                "draft:" + id + ":v1", 1, null, null, null,
                Math.min(Math.max(repairRetries, 0), 1), degradeReason, warnings, 0,
                now, null, now.plusDays(7));
        repository.insert(record);
        ObjectNode event = mapper.createObjectNode();
        event.put("draft_id", id);
        event.put("trace_id", traceId);
        event.put("feature", feature);
        event.put("owner_id", user.userId());
        event.put("expires_at", record.expiresAt().toString());
        repository.outbox(user.tenantId(), "ai.draft.created", id, event, traceId);
        return id;
    }

    @Transactional
    public Map<String, Object> view(UserPrincipal user, long id) {
        TenantContext.set(user.tenantId());
        return toView(user, openOwned(load(user, id)));
    }

    @Transactional
    public Map<String, Object> confirm(UserPrincipal user, long id, int version, JsonNode submitted) {
        TenantContext.set(user.tenantId());
        DraftRecord draft = openOwned(load(user, id));
        if ("EXPIRED".equals(draft.status())) {
            throw new AiException(AiErrorCode.DRAFT_EXPIRED, "草稿已过期");
        }
        if (!"PENDING".equals(draft.status()) && !"COMMIT_FAILED".equals(draft.status())) {
            throw new AiException(AiErrorCode.DRAFT_CONFLICT, "草稿状态已变化，请刷新");
        }
        if (draft.version() != version) {
            throw new AiException(AiErrorCode.DRAFT_CONFLICT, "草稿已被更新，请刷新");
        }
        JsonNode envelope = cipher.open(draft.sealedContent());
        JsonNode original = envelope.path("payload");
        JsonNode fin = submitted == null || submitted.isNull() ? original : unwrap(submitted);
        EditRatio.Result edit = "DECOMPOSE".equals(draft.feature())
                ? EditRatio.decompose(original, fin, mapper)
                : EditRatio.daily(original, fin, mapper);
        boolean material = edit.ratio() >= EditRatio.MATERIAL;
        boolean late = OffsetDateTime.now(clock).isAfter(draft.createdAt().plusHours(24));
        String status = material ? "MODIFIED" : "CONFIRMED";
        String outcome = late ? "IGNORED" : (material ? "MODIFIED" : "ACCEPTED");
        Set<String> scopes = "DECOMPOSE".equals(draft.feature()) ? Set.of("task:write") : Set.of("report:write");
        DelegationToken token = tokenExchange.exchange(user, scopes, draft.traceId(), Duration.ofSeconds(60));
        CommitResult result = commit(draft, token, envelope, fin);
        OffsetDateTime now = OffsetDateTime.now(clock);
        BigDecimal ratio = new BigDecimal(Double.toString(edit.ratio()));
        if (!result.ok()) {
            repository.updateDecision(id, version, "COMMIT_FAILED", now, ratio, edit.detail(), null,
                    draft.idempotencyKey(), draft.idempotencyVersion());
            decidedEvent(draft, "COMMIT_FAILED", ratio, late);
            throw new AiException(AiErrorCode.COMMIT_FAILED, result.message() == null ? "业务系统拒绝了这次写入" : result.message());
        }
        ArrayNode refs = mapper.createArrayNode();
        result.ids().forEach(refs::add);
        if (!repository.updateDecision(id, version, status, now, ratio, edit.detail(), refs,
                draft.idempotencyKey(), draft.idempotencyVersion())) {
            throw new AiException(AiErrorCode.DRAFT_CONFLICT, "草稿已被更新，请刷新");
        }
        traces.updateOutcome(user.tenantId(), draft.traceId(), outcome, ratio);
        decidedEvent(draft, status, ratio, late);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("committedIds", result.ids());
        body.put("editRatio", edit.ratio());
        body.put("traceId", draft.traceId());
        body.put("late", late);
        return body;
    }

    @Transactional
    public void discard(UserPrincipal user, long id) {
        TenantContext.set(user.tenantId());
        DraftRecord draft = openOwned(load(user, id));
        if ("EXPIRED".equals(draft.status())) {
            throw new AiException(AiErrorCode.DRAFT_EXPIRED, "草稿已过期");
        }
        if (!"PENDING".equals(draft.status())) {
            throw new AiException(AiErrorCode.DRAFT_CONFLICT, "草稿状态已变化，请刷新");
        }
        boolean late = OffsetDateTime.now(clock).isAfter(draft.createdAt().plusHours(24));
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!repository.updateDecision(id, draft.version(), "DISCARDED", now, null, null, null,
                draft.idempotencyKey(), draft.idempotencyVersion())) {
            throw new AiException(AiErrorCode.DRAFT_CONFLICT, "草稿已被更新，请刷新");
        }
        traces.updateOutcome(user.tenantId(), draft.traceId(), late ? "IGNORED" : "REJECTED", null);
        decidedEvent(draft, "DISCARDED", null, late);
    }

    @Transactional
    public Map<String, Object> revert(UserPrincipal user, long id) {
        TenantContext.set(user.tenantId());
        DraftRecord draft = openOwned(load(user, id));
        if (!"DECOMPOSE".equals(draft.feature())
                || (!"CONFIRMED".equals(draft.status()) && !"MODIFIED".equals(draft.status()))
                || draft.decidedAt() == null
                || OffsetDateTime.now(clock).isAfter(draft.decidedAt().plusHours(24))) {
            throw new AiException(AiErrorCode.UNDO_NOT_ALLOWED, "当前草稿不能撤销");
        }
        List<Long> ids = new ArrayList<>();
        if (draft.appliedRefs() != null) {
            draft.appliedRefs().forEach(node -> ids.add(node.asLong()));
        }
        if (ids.isEmpty()) {
            throw new AiException(AiErrorCode.UNDO_NOT_ALLOWED, "当前草稿不能撤销");
        }
        DelegationToken token = tokenExchange.exchange(user, Set.of("task:write"), draft.traceId(), Duration.ofSeconds(60));
        CommitResult result = business.closeTasks(token, ids, "draft:" + id + ":undo", draft.traceId());
        if (!result.ok()) {
            throw new AiException(AiErrorCode.UNDO_NOT_ALLOWED, result.message() == null ? "当前草稿不能撤销" : result.message());
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!repository.updateDecision(id, draft.version(), "REVERTED", now, draft.editRatio(), draft.editDetail(),
                draft.appliedRefs(), draft.idempotencyKey(), draft.idempotencyVersion())) {
            throw new AiException(AiErrorCode.DRAFT_CONFLICT, "草稿已被更新，请刷新");
        }
        traces.updateOutcome(user.tenantId(), draft.traceId(), "REVERTED", draft.editRatio());
        decidedEvent(draft, "REVERTED", draft.editRatio(), false);
        return Map.of("status", "REVERTED", "traceId", draft.traceId());
    }

    private CommitResult commit(DraftRecord draft, DelegationToken token, JsonNode envelope, JsonNode payload) {
        if ("DECOMPOSE".equals(draft.feature())) {
            Long parent = envelope.hasNonNull("parentTaskId") ? envelope.get("parentTaskId").asLong() : draft.targetId();
            if (parent == null) {
                return new CommitResult(false, List.of(), "缺少父任务，无法创建子任务");
            }
            return business.createSubtasks(token, parent, payload.path("subtasks"), draft.idempotencyKey(),
                    draft.traceId(), draft.id());
        }
        String date = envelope.path("reportDate").asText(null);
        if (date == null) {
            return new CommitResult(false, List.of(), "缺少日报日期");
        }
        return business.saveDailyDraft(token, LocalDate.parse(date), payload, draft.idempotencyKey(),
                draft.traceId(), draft.id());
    }

    private DraftRecord load(UserPrincipal user, long id) {
        DraftRecord draft = repository.find(id).orElseThrow(() -> new AiException(AiErrorCode.NOT_FOUND, "草稿不存在"));
        if (draft.ownerId() != user.userId()) {
            throw new AiException(AiErrorCode.NOT_FOUND, "草稿不存在");
        }
        return draft;
    }

    private DraftRecord openOwned(DraftRecord draft) {
        if ("PENDING".equals(draft.status()) && !draft.expiresAt().isAfter(OffsetDateTime.now(clock))) {
            repository.updateDecision(draft.id(), draft.version(), "EXPIRED", OffsetDateTime.now(clock),
                    null, null, null, draft.idempotencyKey(), draft.idempotencyVersion());
            traces.updateOutcome(draft.tenantId(), draft.traceId(), "EXPIRED", null);
            return repository.find(draft.id()).orElse(draft);
        }
        return draft;
    }

    private Map<String, Object> toView(UserPrincipal user, DraftRecord draft) {
        JsonNode envelope = cipher.open(draft.sealedContent());
        boolean ignored = "PENDING".equals(draft.status())
                && OffsetDateTime.now(clock).isAfter(draft.createdAt().plusHours(24));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", Long.toString(draft.id()));
        body.put("feature", draft.feature());
        body.put("status", draft.status());
        body.put("content", envelope.path("payload"));
        body.put("version", draft.version());
        body.put("expiresAt", draft.expiresAt().toString());
        body.put("ignored", ignored);
        body.put("traceId", draft.traceId());
        body.put("warnings", envelope.path("warnings"));
        if (draft.degradeReason() != null && !"BACKUP_MODEL".equals(draft.degradeReason())) {
            body.put("degradeReason", draft.degradeReason());
            body.put("mode", "SIMPLIFIED");
        }
        if (draft.editRatio() != null) {
            body.put("editRatio", draft.editRatio());
        }
        return body;
    }

    private void decidedEvent(DraftRecord draft, String status, BigDecimal ratio, boolean late) {
        ObjectNode event = mapper.createObjectNode();
        event.put("draft_id", draft.id());
        event.put("trace_id", draft.traceId());
        event.put("feature", draft.feature());
        event.put("status", status);
        event.put("late", late);
        if (ratio != null) {
            event.put("edit_ratio", ratio);
        }
        repository.outbox(draft.tenantId(), "ai.draft.decided", draft.id(), event, draft.traceId());
    }

    private static JsonNode unwrap(JsonNode submitted) {
        return submitted.has("payload") ? submitted.get("payload") : submitted;
    }
}
