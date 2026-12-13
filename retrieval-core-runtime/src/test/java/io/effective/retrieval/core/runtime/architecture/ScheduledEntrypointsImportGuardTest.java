package io.effective.retrieval.core.runtime.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T027 (US1, FR-011, research D6) — plugin-first boundary for the feature-158 section: the read model + the
 * overview value type reference the scheduling kinds ONLY as the literal STRINGS
 * {@code "scheduling.scheduled_method"}/{@code "scheduling.quartz_job"} and import NO
 * {@code io.effective.retrieval.plugin.*} type.
 */
class ScheduledEntrypointsImportGuardTest {

    private static final List<String> GUARDED = List.of(
            "ArchitectureReadModel.java",
            "ArchitectureOverview.java");

    @Test
    void coreArchitectureSourcesReferenceSchedulingKindsAsStringsOnlyAndImportNoPlugin() throws IOException {
        Path dir = sourceDir();
        boolean sawScheduledMethodLiteral = false;
        for (String fileName : GUARDED) {
            Path file = dir.resolve(fileName);
            assertThat(Files.exists(file)).as("guarded source present: " + fileName).isTrue();
            List<String> lines = Files.readAllLines(file);

            // No plugin import.
            assertThat(lines.stream().map(String::strip).filter(l -> l.startsWith("import ")))
                    .as(fileName + " must not import io.effective.retrieval.plugin.*")
                    .noneMatch(l -> l.contains("io.effective.retrieval.plugin"));

            String body = String.join("\n", lines);
            if (body.contains("scheduling.scheduled_method")) {
                // The kind is referenced ONLY as a quoted string literal.
                assertThat(body).contains("\"scheduling.scheduled_method\"");
                sawScheduledMethodLiteral = true;
            }
            if (body.contains("scheduling.quartz_job")) {
                assertThat(body).contains("\"scheduling.quartz_job\"");
            }
        }
        assertThat(sawScheduledMethodLiteral)
                .as("the read model references the scheduling kind strings").isTrue();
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
