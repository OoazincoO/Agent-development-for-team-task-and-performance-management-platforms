package com.teamtask.aiassistant.prompt;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

@Component
public class PromptComposer {

    private final String rules;
    private final String decomposePrefix;
    private final String dailyPrefix;
    private final String decomposeUser;
    private final String dailyUser;
    private final SecureRandom random = new SecureRandom();

    public PromptComposer() {
        this.rules = load("prompts/_common/rules@v1.md").strip();
        String tools = "可用工具：无。模型不得请求任何工具。";
        String ending = "输出要求：只输出一个 json 对象，不要使用 Markdown 代码块。";
        this.decomposePrefix = String.join("\n\n", rules,
                load("prompts/decompose/v1/system.md").strip(),
                tools,
                load("prompts/decompose/v1/fewshot.md").strip(),
                ending);
        this.dailyPrefix = String.join("\n\n", rules,
                load("prompts/daily_report/v1/system.md").strip(),
                tools,
                load("prompts/daily_report/v1/fewshot.md").strip(),
                ending);
        this.decomposeUser = load("prompts/decompose/v1/user.tmpl");
        this.dailyUser = load("prompts/daily_report/v1/user.tmpl");
    }

    public PromptParts decompose(String taskJson, JsonNode similarItems, String today, String workdays) {
        String seed = taskJson + (similarItems == null ? "" : similarItems.toString());
        String boundary = boundary(seed);
        String user = decomposeUser
                .replace("{{today}}", today)
                .replace("{{workdays_to_due}}", workdays)
                .replace("{{boundary}}", boundary)
                .replace("{{task_json}}", taskJson)
                .replace("{{similar_blocks}}", similarBlocks(similarItems, boundary));
        return new PromptParts(decomposePrefix, user, count(user));
    }

    public PromptParts daily(String activityJson, String today) {
        String boundary = boundary(activityJson);
        String user = dailyUser
                .replace("{{today}}", today)
                .replace("{{boundary}}", boundary)
                .replace("{{activity_json}}", activityJson);
        return new PromptParts(dailyPrefix, user, count(user));
    }

    public String similarBlocks(JsonNode items, String boundary) {
        if (items == null || items.isEmpty()) {
            return "（没有检索到相似的历史任务，请按通用工作流程拆解。）";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode item : items) {
            sb.append("<data id=\"").append(boundary).append("\" kind=\"similar_task\" ref=\"")
                    .append(item.path("ref").asText()).append("\">\n")
                    .append(item.toString()).append("\n</data>\n");
        }
        return sb.toString().strip();
    }

    public String decomposePrefix() {
        return decomposePrefix;
    }

    private String boundary(String data) {
        for (int i = 0; i < 5; i++) {
            byte[] buf = new byte[8];
            random.nextBytes(buf);
            String boundary = HexFormat.of().formatHex(buf);
            if (!data.contains(boundary)) {
                return boundary;
            }
        }
        return "b" + System.nanoTime();
    }

    private static int count(String user) {
        int n = 0;
        int from = 0;
        while (true) {
            int at = user.indexOf("<data ", from);
            if (at < 0) {
                return n;
            }
            n++;
            from = at + 6;
        }
    }

    private static String load(String path) {
        try (var in = PromptComposer.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("缺少 Prompt " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record PromptParts(String system, String user, int untrustedBlocks) {
    }
}
