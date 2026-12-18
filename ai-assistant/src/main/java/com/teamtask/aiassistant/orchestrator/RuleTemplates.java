package com.teamtask.aiassistant.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

@Component
public class RuleTemplates {

    private static final String[] DECOMPOSE_TITLES = {
            "澄清需求范围", "设计实施方案", "完成开发实现", "完成自测", "完成联调", "组织验收"
    };

    private final ObjectMapper mapper;

    public RuleTemplates(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ObjectNode decompose(JsonNode task) {
        String priority = task.path("priority").asText("P2");
        if (!priority.matches("P[0-3]")) {
            priority = "P2";
        }
        double parent = task.hasNonNull("estimateHours") ? task.path("estimateHours").asDouble() : 24;
        double each = Math.max(0.5, Math.round((parent / DECOMPOSE_TITLES.length) * 2.0) / 2.0);
        ObjectNode root = mapper.createObjectNode();
        root.put("needMoreInfo", false);
        var subtasks = root.putArray("subtasks");
        for (int i = 0; i < DECOMPOSE_TITLES.length; i++) {
            ObjectNode item = subtasks.addObject();
            item.put("index", i);
            item.put("title", DECOMPOSE_TITLES[i]);
            item.put("description", "按父任务范围完成这一步");
            item.set("estimateHours", mapper.getNodeFactory().numberNode(new java.math.BigDecimal(Double.toString(each))));
            item.put("priority", priority);
            item.putArray("dependsOn");
            item.put("acceptance", "结果可被验收");
            if (i > 0) {
                item.withArray("dependsOn").add(i - 1);
            }
        }
        root.putArray("references");
        root.put("notes", "当前为简化模式，建议手动调整");
        return root;
    }

    public ObjectNode daily(JsonNode activity) {
        ObjectNode root = mapper.createObjectNode();
        var done = root.putArray("done");
        var hours = root.putArray("hours");
        root.putArray("inProgress");
        root.putArray("blockers");
        var plan = root.putArray("planTomorrow");
        if (activity.path("activities").isEmpty()) {
            String yesterday = activity.path("yesterdayPlan").asText("");
            String text = yesterday.isBlank() ? "补充明日计划" : truncate(yesterday, 100);
            plan.addObject().put("text", text).put("suggested", true);
            root.put("summary", "当天没有系统活动记录，已根据昨日计划生成草稿。");
            return root;
        }
        int index = 0;
        for (JsonNode item : activity.path("activities")) {
            if (index >= 20) {
                break;
            }
            done.addObject()
                    .put("text", truncate(item.path("text").asText("推进手头任务"), 100))
                    .putArray("refs").add(item.path("ref").asText());
            if (item.hasNonNull("hours")) {
                ObjectNode hour = hours.addObject();
                hour.put("taskRef", item.path("taskRef").asText());
                hour.set("value", mapper.getNodeFactory().numberNode(new java.math.BigDecimal(item.path("hours").asText())));
                hour.put("needsConfirm", false);
            }
            index++;
        }
        JsonNode open = activity.path("openTasks");
        if (open.isArray() && !open.isEmpty()) {
            plan.addObject()
                    .put("text", truncate("继续处理" + open.get(0).path("title").asText("进行中的任务"), 100))
                    .put("taskRef", open.get(0).path("taskRef").asText())
                    .put("suggested", true);
        } else {
            plan.addObject().put("text", "整理明日计划").put("suggested", true);
        }
        root.put("summary", "根据当天活动整理的简化草稿。");
        return root;
    }

    private static String truncate(String value, int max) {
        if (value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
