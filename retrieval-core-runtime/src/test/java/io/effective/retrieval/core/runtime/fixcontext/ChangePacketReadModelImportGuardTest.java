package io.effective.retrieval.core.runtime.fixcontext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — plugin-first guard (constitution I). The new pure {@code ChangePacketReadModel} and its value
 * records compose ONLY typed VALUES from existing core read models; they MUST NOT import any
 * {@code io.effective.retrieval.plugin.*} package. Mirrors {@code FixContextReadModelImportGuardTest}.
 */
class ChangePacketReadModelImportGuardTest {

    private static final List<String> GUARDED = List.of(
            "ChangePacketReadModel.java",
            "ChangePacketTestView.java",
            "OmittedSection.java",
            "NextStep.java",
            "Intent.java");

    @Test
    void changePacketSourcesDoNotImportAnyPluginPackage() throws IOException {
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
                + "fixcontext");
    }
}
