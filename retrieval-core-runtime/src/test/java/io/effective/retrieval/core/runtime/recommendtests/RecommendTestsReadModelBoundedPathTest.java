package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Feature 152 T014 (US1, TQ item 8, FR-019) — the read model uses ONLY artifact/linksTo/linksFrom (+ the
 * delegated coverage walk); a throwing {@code linksUnboundedScan} double fails if the read path touches the
 * unbounded scan. The import-guard (no plugin.* import) is asserted by reflection.
 */
class RecommendTestsReadModelBoundedPathTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";
    private static final String CLS = "java.class:org.x.Svc";

    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder()
                .method(M, "save")
                .clazz(CLS, "Svc")
                .method("java.method:org.x.SvcTest#savesP", "savesP")
                .testMethod("test.junit.method:org.x.SvcTest#savesP", "savesP",
                        "api/src/test/java/org/x/SvcTest.java")
                .method("java.method:org.x.Caller#use()", "use")
                .link(CLS, M, "declares", Confidence.EXACT)
                .link("java.method:org.x.SvcTest#savesP", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#savesP", "java.method:org.x.SvcTest#savesP",
                        "same_method_as", Confidence.EXACT)
                .link("java.method:org.x.Caller#use()", M, "calls", Confidence.INFERRED) // a radius caller
                .buildNoUnboundedScan();
    }

    @Test
    void recommendAvoidsUnboundedScanIncludingTheRadiusTier() {
        GraphSnapshot g = graph();
        assertThatCode(() -> {
            model.recommend(g, List.of(M), true, 50);
            model.recommend(g, List.of(CLS), true, 50);
        }).doesNotThrowAnyException();
    }

    @Test
    void stillReturnsRecommendationsThroughTheBoundedDouble() {
        // DISTINCT from the sibling no-throw bounded-scan guard: this pins the actual content that
        // survives the bounded double — the single direct-evidence test bound via the calls edge.
        assertThat(model.recommend(graph(), List.of(M), true, 50).directEvidenceTests())
                .singleElement()
                .extracting(RecommendedTest::testId)
                .isEqualTo("test.junit.method:org.x.SvcTest#savesP");
    }

    private static final List<String> GUARDED = List.of(
            "RecommendTestsReadModel.java", "RecommendTestsResult.java", "RecommendedTest.java",
            "CoversEntry.java", "CoverageGap.java", "Tier.java");

    @Test
    void coreRecommendTestsSourcesDoNotImportAnyPluginPackage() throws IOException {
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
                + "recommendtests");
    }
}
