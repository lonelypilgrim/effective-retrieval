package io.effective.retrieval.core.runtime.negative;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T010, FR-004/Principle I) — plugin-first guard mirroring
 * {@code FixContextReadModelImportGuardTest}. Every {@code negative} source (records, read model, config,
 * codes, and every rule evaluator) references kinds/links/fields as namespaced STRINGS only and MUST NOT
 * import any {@code io.effective.retrieval.plugin.*} package.
 *
 * <p>Honest scope (I2): this catches PACKAGE imports only — a drifted link-type/field-name STRING constant
 * compiles and silently yields zero constraints with the guard still green. The per-rule graph-fixture FIRING
 * tests (with EXACT expected evidence ids) are what make a string drift fail loudly.
 */
class NegativeConstraintsReadModelImportGuardTest {

    @Test
    void everyNegativeSourceAvoidsPluginPackageImports() throws IOException {
        Path dir = sourceDir();
        List<Path> sources;
        try (Stream<Path> walk = Files.walk(dir)) {
            sources = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        assertThat(sources)
                .as("the negative package has source files")
                .isNotEmpty();
        for (Path file : sources) {
            List<String> importLines = Files.readAllLines(file).stream()
                    .map(String::strip)
                    .filter(line -> line.startsWith("import "))
                    .toList();
            assertThat(importLines)
                    .as(file.getFileName() + " must not import io.effective.retrieval.plugin.*")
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
                + "negative");
    }
}
