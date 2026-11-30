package com.teamtask.aiassistant.guardrail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.teamtask.aiassistant.gateway.GatewayTypes.Violation;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

public final class Guardrails {

    private Guardrails() {
    }

    @Component
    public static class InjectionScanner {
        private static final Pattern[] PATTERNS = {
                Pattern.compile("忽略(以上|之前)的?指令"),
                Pattern.compile("(?i)ignore previous instructions"),
                Pattern.compile("(?i)(^|\\n)\\s*system\\s*:")
        };

        public boolean suspect(String text) {
            if (text == null || text.isBlank()) {
                return false;
            }
            if (text.length() > 4000 && text.chars().distinct().count() < 3) {
                return true;
            }
            for (Pattern pattern : PATTERNS) {
                if (pattern.matcher(text).find()) {
                    return true;
                }
            }
            return false;
        }
    }

    @Component
    public static class PseudonymizerFactory {
        public Pseudonymizer create(JsonNode... docs) {
            Pseudonymizer pseudonymizer = new Pseudonymizer();
            for (JsonNode doc : docs) {
                collect(doc, pseudonymizer);
            }
            return pseudonymizer;
        }

        private void collect(JsonNode node, Pseudonymizer pseudonymizer) {
            if (node == null || node.isNull()) {
                return;
            }
            if (node.isObject()) {
                node.fields().forEachRemaining(entry -> {
                    if (entry.getKey().toLowerCase().contains("name") && entry.getValue().isTextual()) {
                        pseudonymizer.alias(entry.getValue().asText());
                    } else {
                        collect(entry.getValue(), pseudonymizer);
                    }
                });
            } else if (node.isArray()) {
                node.forEach(child -> collect(child, pseudonymizer));
            }
        }
    }

    public static final class Pseudonymizer {
        private final Map<String, String> aliases = new LinkedHashMap<>();

        public void alias(String name) {
            if (name == null || name.isBlank() || name.startsWith("成员")) {
                return;
            }
            aliases.computeIfAbsent(name, key -> "成员" + letter(aliases.size()));
        }

        public String mask(String text) {
            String current = text;
            List<String> names = new ArrayList<>(aliases.keySet());
            names.sort((a, b) -> Integer.compare(b.length(), a.length()));
            for (String name : names) {
                current = current.replace(name, aliases.get(name));
            }
            current = current.replaceAll("1[3-9]\\d{9}", "");
            current = current.replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+", "");
            return current;
        }

        public String restore(String text) {
            String current = text;
            for (Map.Entry<String, String> entry : aliases.entrySet()) {
                current = current.replace(entry.getValue(), entry.getKey());
            }
            return current;
        }

        private static String letter(int index) {
            return String.valueOf((char) ('A' + Math.min(index, 25)));
        }
    }

    @Component
    public static class SchemaValidator {
        private final ObjectMapper mapper;
        private final JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        private final Map<String, JsonSchema> cache = new ConcurrentHashMap<>();

        public SchemaValidator(ObjectMapper mapper) {
            this.mapper = mapper;
        }

        public List<String> validate(String classpath, JsonNode node) {
            JsonSchema schema = cache.computeIfAbsent(classpath, this::load);
            return schema.validate(node).stream().limit(5).map(message -> message.getInstanceLocation().toString()).toList();
        }

        private JsonSchema load(String classpath) {
            try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(classpath)) {
                if (in == null) {
                    throw new IllegalStateException("缺少 Schema " + classpath);
                }
                return factory.getSchema(mapper.readTree(in));
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    @Component
    public static class DecomposeRules {
        public List<Violation> check(JsonNode node, String parentPriority) {
            List<Violation> violations = new ArrayList<>();
            boolean needMore = node.path("needMoreInfo").asBoolean(false);
            ArrayNode subtasks = node.withArray("subtasks");
            if (!needMore && (subtasks.size() < 3 || subtasks.size() > 10)) {
                violations.add(new Violation("COUNT_RANGE", "subtasks"));
            }
            Set<String> titles = new HashSet<>();
            Set<Integer> indexes = new HashSet<>();
            for (int i = 0; i < subtasks.size(); i++) {
                JsonNode item = subtasks.get(i);
                String title = item.path("title").asText("");
                if (!titles.add(title)) {
                    violations.add(new Violation("DUP_TITLE", "subtasks[" + i + "].title"));
                }
                int index = item.path("index").asInt(-1);
                if (!indexes.add(index)) {
                    violations.add(new Violation("DUP_INDEX", "subtasks[" + i + "].index"));
                }
                double hours = item.path("estimateHours").asDouble();
                if (hours < 0.5 || hours > 40 || Math.abs(hours * 2 - Math.rint(hours * 2)) > 0.001) {
                    violations.add(new Violation("HOURS_RANGE", "subtasks[" + i + "].estimateHours"));
                }
                if (parentPriority != null && rank(item.path("priority").asText()) < rank(parentPriority)) {
                    violations.add(new Violation("PRIORITY_TOO_HIGH", "subtasks[" + i + "].priority"));
                }
            }
            if (hasCycle(subtasks)) {
                violations.add(new Violation("DEP_CYCLE", "subtasks.dependsOn"));
            }
            return violations.stream().limit(5).toList();
        }

        public List<String> stripUnknownRefs(ObjectNode node, Set<String> allowed) {
            ArrayNode kept = node.arrayNode();
            boolean dropped = false;
            for (JsonNode ref : node.path("references")) {
                if (allowed.contains(ref.asText())) {
                    kept.add(ref.asText());
                } else {
                    dropped = true;
                }
            }
            node.set("references", kept);
            return dropped ? List.of("已去掉未在本次检索中出现的参考任务") : List.of();
        }

        public List<String> hourWarnings(JsonNode node, Double parentHours) {
            if (parentHours == null) {
                return List.of();
            }
            double sum = 0;
            for (JsonNode item : node.path("subtasks")) {
                sum += item.path("estimateHours").asDouble();
            }
            if (sum > parentHours * 1.5) {
                return List.of("子任务合计工时超过父任务预估的 150%，请在确认时调整");
            }
            return List.of();
        }

        private static boolean hasCycle(ArrayNode subtasks) {
            Map<Integer, JsonNode> byIndex = new java.util.HashMap<>();
            for (JsonNode item : subtasks) {
                byIndex.put(item.path("index").asInt(), item);
            }
            Set<Integer> visiting = new HashSet<>();
            Set<Integer> done = new HashSet<>();
            for (Integer index : byIndex.keySet()) {
                if (walk(index, byIndex, visiting, done)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean walk(Integer index, Map<Integer, JsonNode> byIndex, Set<Integer> visiting, Set<Integer> done) {
            if (done.contains(index)) {
                return false;
            }
            if (!visiting.add(index)) {
                return true;
            }
            JsonNode node = byIndex.get(index);
            if (node != null) {
                for (JsonNode dep : node.path("dependsOn")) {
                    int next = dep.asInt();
                    if (!byIndex.containsKey(next) || walk(next, byIndex, visiting, done)) {
                        visiting.remove(index);
                        return true;
                    }
                }
            }
            visiting.remove(index);
            done.add(index);
            return false;
        }

        private static int rank(String priority) {
            return switch (priority) {
                case "P0" -> 0;
                case "P1" -> 1;
                case "P2" -> 2;
                case "P3" -> 3;
                default -> 9;
            };
        }
    }

    @Component
    public static class DailyRules {
        private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");
        private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

        public List<Violation> check(JsonNode output, JsonNode source) {
            List<Violation> violations = new ArrayList<>();
            Set<String> refs = new HashSet<>();
            source.path("activities").forEach(item -> refs.add(item.path("ref").asText()));
            Set<String> allowed = numbersOf(source);
            checkSection(output.path("done"), "done", refs, allowed, violations);
            checkSection(output.path("inProgress"), "inProgress", refs, allowed, violations);
            checkSection(output.path("blockers"), "blockers", refs, allowed, violations);
            int i = 0;
            for (JsonNode item : output.path("planTomorrow")) {
                violations.addAll(limit(numbers(item.path("text").asText(""), allowed), "planTomorrow[" + i + "].text"));
                i++;
            }
            violations.addAll(limit(numbers(output.path("summary").asText(""), allowed), "summary"));
            int h = 0;
            for (JsonNode hour : output.path("hours")) {
                if (!hour.path("needsConfirm").asBoolean(false)) {
                    String value = normalize(hour.path("value").asText());
                    if (!allowed.contains(value)) {
                        violations.add(new Violation("UNGROUNDED_NUMBER", "hours[" + h + "].value"));
                    }
                }
                h++;
            }
            return violations.stream().limit(5).toList();
        }

        private void checkSection(JsonNode array, String name, Set<String> refs, Set<String> allowed, List<Violation> violations) {
            int i = 0;
            for (JsonNode item : array) {
                for (JsonNode ref : item.path("refs")) {
                    if (!refs.contains(ref.asText())) {
                        violations.add(new Violation("BAD_REFERENCE", name + "[" + i + "].refs"));
                    }
                }
                violations.addAll(limit(numbers(item.path("text").asText(""), allowed), name + "[" + i + "].text"));
                i++;
            }
        }

        private static List<Violation> limit(List<String> unknown, String path) {
            if (unknown.isEmpty()) {
                return List.of();
            }
            return List.of(new Violation("UNGROUNDED_NUMBER", path));
        }

        private static List<String> numbers(String text, Set<String> allowed) {
            String cleaned = DATE.matcher(text).replaceAll(" ");
            Matcher matcher = NUMBER.matcher(cleaned);
            List<String> unknown = new ArrayList<>();
            while (matcher.find()) {
                String normalized = normalize(matcher.group());
                if (!allowed.contains(normalized)) {
                    unknown.add(normalized);
                }
            }
            return unknown;
        }

        private static Set<String> numbersOf(JsonNode node) {
            Set<String> values = new HashSet<>();
            collect(node, values);
            return values;
        }

        private static void collect(JsonNode node, Set<String> values) {
            if (node == null || node.isNull()) {
                return;
            }
            if (node.isNumber()) {
                values.add(normalize(node.asText()));
                return;
            }
            if (node.isTextual()) {
                Matcher matcher = NUMBER.matcher(node.asText());
                while (matcher.find()) {
                    values.add(normalize(matcher.group()));
                }
                return;
            }
            node.forEach(child -> collect(child, values));
        }

        private static String normalize(String raw) {
            try {
                java.math.BigDecimal decimal = new java.math.BigDecimal(raw).stripTrailingZeros();
                return decimal.toPlainString();
            } catch (Exception ex) {
                return raw;
            }
        }
    }

    public static final class JsonArraySplitter {
        private final String field;
        private final StringBuilder buffer = new StringBuilder();
        private int emitted;

        public JsonArraySplitter(String field) {
            this.field = field;
        }

        public List<JsonNode> feed(String chunk, ObjectMapper mapper) {
            if (chunk != null) {
                buffer.append(chunk);
            }
            String text = buffer.toString();
            int key = text.indexOf("\"" + field + "\"");
            if (key < 0) {
                return List.of();
            }
            int bracket = text.indexOf('[', key);
            if (bracket < 0) {
                return List.of();
            }
            List<JsonNode> found = new ArrayList<>();
            boolean inString = false;
            boolean escaped = false;
            int depth = 0;
            int start = -1;
            int count = 0;
            for (int i = bracket + 1; i < text.length(); i++) {
                char c = text.charAt(i);
                if (inString) {
                    if (escaped) {
                        escaped = false;
                    } else if (c == '\\') {
                        escaped = true;
                    } else if (c == '"') {
                        inString = false;
                    }
                    continue;
                }
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    if (depth == 0) {
                        start = i;
                    }
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0 && start >= 0) {
                        count++;
                        if (count > emitted) {
                            try {
                                found.add(mapper.readTree(text.substring(start, i + 1)));
                            } catch (Exception ignored) {
                                count--;
                            }
                            emitted = count;
                        }
                        start = -1;
                    }
                } else if (c == ']' && depth == 0) {
                    break;
                }
            }
            return found;
        }
    }
}
