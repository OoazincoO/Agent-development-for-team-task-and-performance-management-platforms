package com.teamtask.aiassistant.draft;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class EditRatio {

    public static final double MATERIAL = 0.05;

    private EditRatio() {
    }

    public record Result(double ratio, ObjectNode detail) {
    }

    public static Result decompose(JsonNode original, JsonNode edited, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        List<JsonNode> left = items(original);
        List<JsonNode> right = items(edited);
        boolean[] used = new boolean[right.size()];
        double changed = 0;
        int deleted = 0;
        for (JsonNode ai : left) {
            int best = -1;
            double bestScore = 0;
            for (int i = 0; i < right.size(); i++) {
                if (used[i]) {
                    continue;
                }
                double score = similarity(ai.path("title").asText(""), right.get(i).path("title").asText(""));
                if (score > bestScore) {
                    bestScore = score;
                    best = i;
                }
            }
            if (best >= 0 && bestScore >= 0.6) {
                used[best] = true;
                changed += modifiedFields(ai, right.get(best)) / 5.0;
            } else {
                deleted++;
            }
        }
        int added = 0;
        for (boolean flag : used) {
            if (!flag) {
                added++;
            }
        }
        int denom = Math.max(left.size(), right.size());
        double ratio = denom == 0 ? 0 : (added + deleted + changed) / denom;
        ObjectNode detail = mapper.createObjectNode();
        detail.put("added", added);
        detail.put("deleted", deleted);
        detail.put("ratio", round4(ratio));
        return new Result(round4(ratio), detail);
    }

    public static Result daily(JsonNode original, JsonNode edited, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        String[] fields = {"done", "inProgress", "blockers", "planTomorrow", "summary"};
        double weighted = 0;
        double weight = 0;
        boolean hoursModified = false;
        for (String field : fields) {
            String a = textOf(original, field);
            String b = textOf(edited, field);
            int max = Math.max(a.length(), b.length());
            if (max == 0) {
                continue;
            }
            double part = (double) levenshtein(a, b) / max;
            weighted += part * max;
            weight += max;
        }
        String hoursA = textOf(original, "hours");
        String hoursB = textOf(edited, "hours");
        if (!hoursA.equals(hoursB)) {
            hoursModified = true;
            weighted += Math.max(hoursA.length(), hoursB.length());
            weight += Math.max(1, Math.max(hoursA.length(), hoursB.length()));
        }
        double ratio = weight == 0 ? 0 : weighted / weight;
        ObjectNode detail = mapper.createObjectNode();
        detail.put("ratio", round4(ratio));
        detail.put("hours_modified", hoursModified);
        return new Result(round4(ratio), detail);
    }

    private static List<JsonNode> items(JsonNode root) {
        JsonNode payload = root.has("payload") ? root.get("payload") : root;
        List<JsonNode> list = new ArrayList<>();
        payload.path("subtasks").forEach(list::add);
        return list;
    }

    private static int modifiedFields(JsonNode a, JsonNode b) {
        int n = 0;
        if (!a.path("title").asText("").equals(b.path("title").asText(""))) {
            n++;
        }
        if (!a.path("description").asText("").equals(b.path("description").asText(""))) {
            n++;
        }
        if (!a.path("priority").asText("").equals(b.path("priority").asText(""))) {
            n++;
        }
        if (!a.path("acceptance").asText("").equals(b.path("acceptance").asText(""))) {
            n++;
        }
        if (Math.abs(a.path("estimateHours").asDouble() - b.path("estimateHours").asDouble()) > 0.001) {
            n++;
        }
        return n;
    }

    private static String textOf(JsonNode root, String field) {
        JsonNode payload = root.has("payload") ? root.get("payload") : root;
        JsonNode node = payload.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return "";
        }
        if (node.isTextual()) {
            return node.asText();
        }
        StringBuilder sb = new StringBuilder();
        node.forEach(item -> {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(item.path("text").asText(item.toString()));
        });
        return sb.toString();
    }

    static double similarity(String a, String b) {
        int max = Math.max(a.length(), b.length());
        if (max == 0) {
            return 1;
        }
        return 1.0 - ((double) levenshtein(a, b) / max);
    }

    static int levenshtein(String a, String b) {
        if (a.length() > 5000 || b.length() > 5000) {
            a = a.substring(0, Math.min(5000, a.length()));
            b = b.substring(0, Math.min(5000, b.length()));
        }
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev;
            prev = cur;
            cur = swap;
            Arrays.fill(cur, 0);
        }
        return prev[b.length()];
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
