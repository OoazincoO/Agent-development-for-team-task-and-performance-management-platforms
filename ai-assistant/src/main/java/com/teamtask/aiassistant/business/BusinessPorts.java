package com.teamtask.aiassistant.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.teamtask.aiassistant.security.DelegationToken;
import com.teamtask.aiassistant.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;

public final class BusinessPorts {

    private BusinessPorts() {
    }

    public record CommitResult(boolean ok, List<Long> ids, String message) {
    }

    public interface BusinessReadClient {
        JsonNode getTask(DelegationToken token, long taskId, String scenario);

        JsonNode searchTasks(DelegationToken token, JsonNode args, String scenario);

        JsonNode dayActivity(DelegationToken token, LocalDate date, String scenario);
    }

    public interface BusinessWriteClient {
        CommitResult createSubtasks(DelegationToken token, long parentId, JsonNode subtasks, String idempotencyKey, String traceId, long draftId);

        CommitResult saveDailyDraft(DelegationToken token, LocalDate date, JsonNode content, String idempotencyKey, String traceId, long draftId);

        CommitResult closeTasks(DelegationToken token, List<Long> ids, String idempotencyKey, String traceId);
    }

    public interface SimilarTaskSource {
        List<JsonNode> search(UserPrincipal user, String title, String description, int limit);
    }

    public interface PersonalAccess {
        boolean granted(long applicant, long target);
    }
}
