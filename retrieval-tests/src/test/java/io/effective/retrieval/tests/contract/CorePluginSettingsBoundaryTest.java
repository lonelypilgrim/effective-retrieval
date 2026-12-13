package io.effective.retrieval.tests.contract;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Asserts that core-runtime and core-api source files do not contain plugin-id string literals.
 *
 * <p>LIMITATION: Detects string literals only. A developer who assigns a plugin-id to a constant
 * ("private static final String X = "spring-beans"") and then switches on the constant can evade
 * this scan. Code review remains the backstop for constant-based evasion.
 *
 * <p>This is a point-in-time snapshot: when a new plugin registers a new plugin-id (e.g.,
 * "javascript" in feature 045), this test MUST be updated in the same feature that introduces
 * the new plugin id to add the new id to the PLUGIN_IDS list below.
 */
class CorePluginSettingsBoundaryTest {

    private static final List<String> PLUGIN_IDS = List.of(
            "spring-beans", "sql-schema", "mybatis", "jpa-hibernate", "java-source",
            // Feature 067 activated these two plugins; their ids must not leak into core source.
            "properties", "tests-junit",
            // Feature 154 — the spring-data-jpa plugin id must not leak into core source (plugin-first).
            "spring-data-jpa",
            // Feature 155 — the maven plugin id must not leak into core source (plugin-first).
            "maven"
    );

    /**
     * Documented false positives: a plugin-id token that ALSO names a Maven POM XML element the core
     * generic POM pre-pass must read by tag name (Feature 122 T022). These are XML element names, not
     * plugin-id decisions — the plugin-first boundary is not crossed.
     */
    private static final List<String> ALLOWED_OCCURRENCES = List.of(
            // MavenProjectRootDetector reads the <properties> POM element by tag name to resolve
            // ${...} version placeholders; "properties" here is the Maven element, not the plugin id.
            "MavenProjectRootDetector.java: \"properties\""
    );

    private static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null && current.getFileName().toString().equals("retrieval-tests")) {
            return current.getParent();
        }
        return current;
    }

    @Test
    void coreRuntimeDoesNotContainPluginIdLiterals() throws IOException {
        Path repoRoot = projectRoot();
        List<Path> sourceDirs = List.of(
                repoRoot.resolve("retrieval-core-runtime/src/main/java"),
                repoRoot.resolve("retrieval-core-api/src/main/java")
        );

        List<String> violations = new ArrayList<>();
        for (Path sourceDir : sourceDirs) {
            if (!Files.isDirectory(sourceDir)) {
                continue;
            }
            try (var walk = Files.walk(sourceDir)) {
                walk.filter(p -> p.toString().endsWith(".java"))
                        .forEach(file -> {
                            try {
                                String content = Files.readString(file);
                                for (String pluginId : PLUGIN_IDS) {
                                    if (content.contains("\"" + pluginId + "\"")) {
                                        String occurrence = file.toString() + ": \"" + pluginId + "\"";
                                        boolean allowed = ALLOWED_OCCURRENCES.stream()
                                                .anyMatch(occurrence::endsWith);
                                        if (!allowed) {
                                            violations.add(occurrence);
                                        }
                                    }
                                }
                            } catch (IOException e) {
                                throw new RuntimeException("Failed to read " + file, e);
                            }
                        });
            }
        }

        assertThat(violations)
                .as("Core source files must not contain plugin-id string literals: " + PLUGIN_IDS)
                .isEmpty();
    }
}
