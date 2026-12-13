package io.effective.retrieval.core.runtime.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 111 — plugin-first guard (FR-001, SC-006). The pure read-model + its value type reference ONLY
 * registered namespaced kind/link/role STRINGS; they MUST NOT import any {@code io.effective.retrieval.plugin.*}
 * package. A static source scan catches an accidental plugin coupling that would break plugin-first boundaries.
 */
class ArchitectureReadModelImportGuardTest {

    private static final List<String> GUARDED = List.of(
            "ArchitectureReadModel.java",
            "ArchitectureOverview.java",
            "ArchitectureOverviewService.java");

    @Test
    void coreArchitectureSourcesDoNotImportAnyPluginPackage() throws IOException {
        Path dir = sourceDir();
        for (String fileName : GUARDED) {
            Path file = dir.resolve(fileName);
            assertThat(Files.exists(file)).as("guarded source present: " + fileName).isTrue();
            List<String> importLines = Files.readAllLines(file).stream()
                    .map(String::strip)
                    .filter(line -> line.startsWith("import "))
                    .toList();
            assertThat(importLines)
                    .as(fileName + " must not import io.effective.retrieval.plugin.*")
                    .noneMatch(line -> line.contains("io.effective.retrieval.plugin"));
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
                + "architecture");
    }
}
