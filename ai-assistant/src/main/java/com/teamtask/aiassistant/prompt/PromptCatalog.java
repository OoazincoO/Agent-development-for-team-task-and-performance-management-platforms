package com.teamtask.aiassistant.prompt;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

@Component
public class PromptCatalog {

    public static final List<String> SHORT_IDS = List.of(
            "decompose.v1", "daily_report.v1", "risk_alert.v1", "efficiency_report.v1", "nlq.v1", "judge.v1");

    private final Map<String, Entry> byFeature;
    private final Map<String, String> common;

    public PromptCatalog() {
        this(load(readRequired("prompts/manifest.yaml"), PromptCatalog::readOptional));
    }

    private PromptCatalog(Loaded loaded) {
        this.byFeature = loaded.byFeature;
        this.common = loaded.common;
    }

    public Entry require(String feature) {
        Entry entry = byFeature.get(feature);
        if (entry == null) {
            throw new IllegalStateException("manifest 缺少功能 " + feature);
        }
        return entry;
    }

    public String commonRules() {
        String text = common.get("_common.rules@v1");
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("缺少公共规则 _common.rules@v1");
        }
        return text.strip();
    }

    public static void failIfMissing(String yaml, java.util.function.Function<String, Optional<String>> files) {
        load(yaml, files);
    }

    private static Loaded load(String yaml, java.util.function.Function<String, Optional<String>> files) {
        Object parsed = new Yaml().load(yaml);
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalStateException("prompts/manifest.yaml 无法解析");
        }
        Map<String, String> common = new LinkedHashMap<>();
        Object commonNode = root.get("common");
        if (commonNode instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    String id = text(map, "version_id");
                    String path = text(map, "path");
                    common.put(id, required(files, path));
                }
            }
        }
        if (!common.containsKey("_common.rules@v1")) {
            throw new IllegalStateException("manifest 缺少 _common.rules@v1");
        }
        Map<String, Entry> byFeature = new LinkedHashMap<>();
        Object prompts = root.get("prompts");
        if (!(prompts instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalStateException("manifest 没有 prompts");
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            String feature = text(map, "feature");
            String fewshot = text(map, "fewshot");
            String lite = text(map, "fewshot_lite");
            String textPath = string(map, "fewshot_text");
            boolean fallback = "DECOMPOSE".equals(feature) || "DAILY_REPORT".equals(feature);
            String fewshotBody = resolveFewshot(files, feature, fewshot, lite, textPath, fallback);
            Entry entry = new Entry(
                    text(map, "version_id"),
                    text(map, "short_id"),
                    feature,
                    "prompts/" + requiredPath(files, text(map, "schema")),
                    required(files, text(map, "system")),
                    required(files, text(map, "user")),
                    fewshotBody);
            byFeature.put(feature, entry);
        }
        return new Loaded(byFeature, common);
    }

    private static String resolveFewshot(java.util.function.Function<String, Optional<String>> files, String feature,
                                         String fewshot, String lite, String textPath, boolean fallback) {
        Optional<String> jsonl = files.apply(fewshot);
        if (jsonl.isPresent()) {
            if (!fallback) {
                required(files, lite);
            } else {
                files.apply(lite);
            }
            return renderJsonl(jsonl.get());
        }
        if (fallback && textPath != null) {
            return required(files, textPath);
        }
        throw new IllegalStateException("缺少 Prompt " + fewshot);
    }

    private static String renderJsonl(String jsonl) {
        StringBuilder sb = new StringBuilder("【示例】");
        for (String line : jsonl.split("\n")) {
            if (!line.isBlank()) {
                sb.append('\n').append(line.strip());
            }
        }
        return sb.toString();
    }

    private static String requiredPath(java.util.function.Function<String, Optional<String>> files, String relative) {
        if (files.apply(relative).isEmpty()) {
            throw new IllegalStateException("缺少 Prompt " + relative);
        }
        return relative;
    }

    private static String required(java.util.function.Function<String, Optional<String>> files, String relative) {
        return files.apply(relative).orElseThrow(() -> new IllegalStateException("缺少 Prompt " + relative));
    }

    private static String text(Map<?, ?> map, String key) {
        String value = string(map, key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("manifest 缺少 " + key);
        }
        return value;
    }

    private static String string(Map<?, ?> map, String key) {
        Object value = map.get(key);
        return value == null ? null : value.toString();
    }

    private static String readRequired(String path) {
        return readOptional(path).orElseThrow(() -> new IllegalStateException("缺少 Prompt " + path));
    }

    private static Optional<String> readOptional(String path) {
        String full = path.startsWith("prompts/") ? path : "prompts/" + path;
        try (InputStream in = PromptCatalog.class.getClassLoader().getResourceAsStream(full)) {
            if (in == null) {
                return Optional.empty();
            }
            return Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Loaded(Map<String, Entry> byFeature, Map<String, String> common) {
    }

    public record Entry(String versionId, String shortId, String feature, String schemaClasspath,
                        String system, String user, String fewshot) {
    }

    static List<String> referenced(String yaml) {
        Object parsed = new Yaml().load(yaml);
        List<String> paths = new ArrayList<>();
        if (parsed instanceof Map<?, ?> root && root.get("prompts") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    for (String key : List.of("schema", "system", "user", "fewshot")) {
                        if (map.get(key) != null) {
                            paths.add(map.get(key).toString());
                        }
                    }
                }
            }
        }
        return paths;
    }
}
