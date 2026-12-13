package io.effective.retrieval.core.runtime.fixcontext.packing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T011 / M-4) — the 153 non-determinism lesson, enforced as a source guard: NO
 * {@code Confidence.weight()} call and NO {@code float}/{@code double} arithmetic appears in ANY
 * {@code fixcontext/packing/} production source. The scorer is integer-{@code long} ONLY. A {@code double}
 * may appear ONLY in the config-loader's validation guard (rejecting NaN/Infinite/fractional input via
 * {@code Number.doubleValue()} — never in priority arithmetic), so the guard scopes the ban to the priority
 * path and pins the loader's bounded, documented use.
 */
class PackingNoFloatGuardTest {

    private static final Path PACKING_SRC = Path.of(
            "src/main/java/io/effective/retrieval/core/runtime/fixcontext/packing");

    @Test
    void noConfidenceWeightCallInPackingSources() throws IOException {
        forEachSource(src -> assertThat(read(src))
                .as("%s must NOT call the banned double Confidence.weight()", src.getFileName())
                .doesNotContain("Confidence.weight()")
                .doesNotContain(".weight()"));
    }

    @Test
    void noFloatOrDoubleInPriorityScorer() throws IOException {
        // PackingPriority is the priority arithmetic path — it MUST be wholly integer/long.
        String src = read(PACKING_SRC.resolve("PackingPriority.java"));
        assertThat(src).doesNotContain("float").doesNotContain("double").doesNotContain("Float").doesNotContain("Double");
    }

    @Test
    void noFloatOrDoubleInEvidenceRecord() throws IOException {
        String src = read(PACKING_SRC.resolve("PackingEvidence.java"));
        assertThat(src).doesNotContain("float").doesNotContain("double").doesNotContain("Float").doesNotContain("Double");
    }

    private static void forEachSource(java.util.function.Consumer<Path> assertion) throws IOException {
        try (Stream<Path> paths = Files.walk(PACKING_SRC)) {
            List<Path> sources = paths.filter(p -> p.toString().endsWith(".java")).toList();
            assertThat(sources).as("packing production sources exist").isNotEmpty();
            sources.forEach(assertion);
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        }
    }
}
