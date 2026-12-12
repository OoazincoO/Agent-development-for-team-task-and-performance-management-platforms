package com.teamtask.aiassistant.draft;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.security.UserPrincipal;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

public final class ReferenceScope {

    private static final Pattern TASK_REF = Pattern.compile("^T-[0-9]+$");
    private static final Pattern PROJECT_REF = Pattern.compile("^P-[0-9]+$");

    private ReferenceScope() {
    }

    public static void seal(ObjectNode envelope, UserPrincipal user) {
        if (envelope.has("allowedRefs")) {
            return;
        }
        ArrayNode refs = envelope.putArray("allowedRefs");
        allowed(user, envelope).forEach(refs::add);
    }

    public static void check(UserPrincipal user, JsonNode envelope, JsonNode submitted) {
        Set<String> allowed = new LinkedHashSet<>();
        JsonNode stored = envelope.path("allowedRefs");
        if (stored.isArray() && !stored.isEmpty()) {
            stored.forEach(node -> allowed.add(node.asText()));
        } else {
            allowed.addAll(allowed(user, envelope));
        }
        Set<String> found = collect(submitted);
        for (String ref : found) {
            if (!allowed.contains(ref)) {
                throw new AiException(AiErrorCode.REFERENCE_OUT_OF_SCOPE, "草稿引用了原范围以外的任务、用户或项目");
            }
            if (ref.startsWith("user:") && "SELF".equals(user.dataScope())
                    && !ref.equals("user:" + user.userId())) {
                throw new AiException(AiErrorCode.REFERENCE_OUT_OF_SCOPE, "草稿引用了原范围以外的任务、用户或项目");
            }
        }
    }

    static Set<String> allowed(UserPrincipal user, JsonNode envelope) {
        Set<String> refs = collect(envelope.path("payload"));
        refs.add("user:" + user.userId());
        if (envelope.hasNonNull("parentTaskId")) {
            long parent = envelope.get("parentTaskId").asLong();
            refs.add("task:" + parent);
            refs.add("task:T-" + parent);
        }
        return refs;
    }

    static Set<String> collect(JsonNode node) {
        Set<String> refs = new LinkedHashSet<>();
        walk(node, null, refs);
        return refs;
    }

    private static void walk(JsonNode node, String field, Set<String> refs) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> walk(entry.getValue(), entry.getKey(), refs));
            return;
        }
        if (node.isArray()) {
            node.forEach(item -> walk(item, field, refs));
            return;
        }
        if (node.isTextual()) {
            String text = node.asText();
            if (TASK_REF.matcher(text).matches()) {
                refs.add("task:" + text);
            } else if (PROJECT_REF.matcher(text).matches()) {
                refs.add("project:" + text);
            }
            return;
        }
        if (node.isNumber() && field != null && node.canConvertToLong()) {
            String key = field.toLowerCase();
            long id = node.asLong();
            if (key.contains("task")) {
                refs.add("task:" + id);
                refs.add("task:T-" + id);
            } else if (key.contains("user") || key.contains("assignee") || key.contains("owner")) {
                refs.add("user:" + id);
            } else if (key.contains("project")) {
                refs.add("project:" + id);
            }
        }
    }
}
