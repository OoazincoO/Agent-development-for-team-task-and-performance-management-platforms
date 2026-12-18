package com.teamtask.app;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlSafetyTest {

    @Test
    void businessSourcesDoNotInterpolateSql() throws IOException {
        Path backend = Path.of("..").toAbsolutePath().normalize();
        List<String> hits = new ArrayList<>();
        try (Stream<Path> files = Files.walk(backend)) {
            files            .filter(path -> Files.isRegularFile(path))
                    .filter(path -> path.toString().contains("/src/main/"))
                    .filter(path -> !path.toString().contains("/target/"))
                    .filter(path -> {
                        String name = path.toString();
                        return name.endsWith(".java") || name.endsWith(".sql") || name.endsWith(".xml");
                    })
                    .forEach(path -> scan(path, hits));
        }
        assertTrue(hits.isEmpty(), () -> "found SQL interpolation: " + hits);
    }

    private static void scan(Path path, List<String> hits) {
        try {
            String text = Files.readString(path);
            if (path.toString().endsWith(".sql") && text.contains("${")) {
                hits.add(path.toString());
                return;
            }
            for (String line : text.split("\n")) {
                String lowered = line.toLowerCase();
                if (line.contains("${") && (lowered.contains("select ") || lowered.contains("insert ")
                        || lowered.contains("update ") || lowered.contains("delete "))) {
                    hits.add(path + " :: " + line.trim());
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
