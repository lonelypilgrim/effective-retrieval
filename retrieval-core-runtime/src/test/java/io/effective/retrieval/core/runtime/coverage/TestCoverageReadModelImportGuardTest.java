package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 113 — decoupling guard (FR-014, SC-003). The coverage read model + value type + service MUST
 * reference ONLY registered namespaced kind/link STRINGS off the {@code GraphSnapshot}; they MUST NOT import
 * any {@code io.effective.retrieval.plugin.*} package NOR any call-resolver type. This keeps coverage a pure
 * function of the persisted graph, so feature 089 (symbol-solver) raising {@code calls} recall improves
 * coverage with no change here. A static source scan catches an accidental coupling.
 */
class TestCoverageReadModelImportGuardTest {

    private static final List<String> GUARDED = List.of(
            "TestCoverageReadModel.java",
            "TestCoverageView.java",
            "TestCoverageService.java");

    private static final List<String> FORBIDDEN_IMPORT_SUBSTRINGS = List.of(
            "io.effective.retrieval.plugin",
            "JavaCallResolver",
            "JavaCallProjectIndex",
            "symbolsolver",
            "com.github.javaparser");

    @Test
    void coverageSourcesDoNotImportPluginOrResolverTypes() throws IOException {
        Path dir = sourceDir();
        for (String fileName : GUARDED) {
            Path file = dir.resolve(fileName);
            assertThat(Files.exists(file)).as("guarded source present: " + fileName).isTrue();
            List<String> importLines = Files.readAllLines(file).stream()
                    .map(String::strip)
                    .filter(line -> line.startsWith("import "))
                    .toList();
            for (String forbidden : FORBIDDEN_IMPORT_SUBSTRINGS) {
                assertThat(importLines)
                        .as(fileName + " must not import '" + forbidden + "'")
                        .noneMatch(line -> line.contains(forbidden));
            }
        }
    }

    private static Path sourceDir() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-runtime/pom.xml"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Unable to locate retrieval-core-runtime module root");
        }
        return current.resolve("retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/"
                + "coverage");
    }
}
