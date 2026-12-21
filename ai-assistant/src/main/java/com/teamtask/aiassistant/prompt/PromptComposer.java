package com.teamtask.aiassistant.prompt;

import com.fasterxml.jackson.databind.JsonNode;
import com.teamtask.aiassistant.prompt.PromptCatalog.Entry;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class PromptComposer {

    private static final String RULES_MARK = "{{> common_rules}}";

    private final PromptCatalog catalog;
    private final String decomposePrefix;
    private final String dailyPrefix;
    private final String decomposeUser;
    private final String dailyUser;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public PromptComposer(PromptCatalog catalog) {
        this.catalog = catalog;
        String rules = catalog.commonRules();
        Entry decompose = catalog.require("DECOMPOSE");
        Entry daily = catalog.require("DAILY_REPORT");
        String tools = "可用工具：无。模型不得请求任何工具。";
        String ending = "输出要求：只输出一个 json 对象，不要使用 Markdown 代码块。";
        this.decomposePrefix = String.join("\n\n", expand(decompose.system(), rules), tools, decompose.fewshot(), ending);
        this.dailyPrefix = String.join("\n\n", expand(daily.system(), rules), tools, daily.fewshot(), ending);
        this.decomposeUser = decompose.user();
        this.dailyUser = daily.user();
    }

    public PromptComposer() {
        this(new PromptCatalog());
    }

    public String versionId(String feature) {
        return catalog.require(feature).versionId();
    }

    public String schemaClasspath(String feature) {
        return catalog.require(feature).schemaClasspath();
    }

    private static String expand(String system, String rules) {
        if (system.contains(RULES_MARK)) {
            return system.replace(RULES_MARK, rules).strip();
        }
        return rules + "\n\n" + system.strip();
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

    public record PromptParts(String system, String user, int untrustedBlocks) {
    }
}
