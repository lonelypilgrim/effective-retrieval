package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LuceneArtifactSearchTestDerankingTest {

    private static final String PROD_PATH = "module/src/main/java/com/example/OrderService.java";
    private static final String TEST_PATH = "module/src/test/java/com/example/OrderService.java";

    @Test
    void defaultFactorOfZeroPointSevenRanksProdAboveTestAtRatioOneOverZeroPointSeven() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService process", PROD_PATH),
                artifact("java.class:com.example.OrderServiceTest", "java.class", "orders", "OrderService",
                        "com.example.OrderServiceTest", "OrderService process test", TEST_PATH)),
                "generation-040");

        List<RankedResult> results = search.search("OrderService", null, null, DEFAULT_CONTROLS);

        assertThat(results).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService",
                        "java.class:com.example.OrderServiceTest");
        double prodScore = results.get(0).score();
        double testScore = results.get(1).score();
        assertThat(prodScore).isCloseTo(1.0, within(0.001));
        assertThat(testScore).isCloseTo(0.7, within(0.001));
        assertThat(prodScore / testScore).isCloseTo(1.0 / 0.7, within(0.001));
    }

    @Test
    void multiTokenQueryAppliesDefaultFactorAtSameRatio() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService process customer", PROD_PATH),
                artifact("java.class:com.example.OrderServiceTest", "java.class", "orders", "OrderService",
                        "com.example.OrderServiceTest", "OrderService process customer test", TEST_PATH)),
                "generation-040");

        List<RankedResult> results = search.search("OrderService process", null, null, DEFAULT_CONTROLS);

        double prodScore = results.get(0).score();
        double testScore = results.get(1).score();
        assertThat(prodScore / testScore).isCloseTo(1.0 / 0.7, within(0.001));
    }

    @Test
    void productionSourceLocationReceivesNoDeranking() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.Util", "java.class", "util", "Util",
                        "com.example.Util", "Util helper", "module/src/main/java/com/example/Util.java")),
                "generation-040");

        List<RankedResult> results = search.search("Util", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).score()).isCloseTo(1.0, within(0.001));
    }

    @Test
    void testSourceLocationReceivesDerankingMultiplier() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.UtilTest", "java.class", "util", "UtilTest",
                        "com.example.UtilTest", "UtilTest verify helper",
                        "module/src/test/java/com/example/UtilTest.java")),
                "generation-040");

        List<RankedResult> results = search.search("UtilTest", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).score()).isCloseTo(0.7, within(0.001));
    }

    @Test
    void noProfileAndNoSettingsAppliesHardCodedDefaultZeroPointSeven() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        // No configure(...) call — searcher uses SearchSettings.DEFAULT.
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService process", PROD_PATH),
                artifact("java.class:com.example.OrderServiceTest", "java.class", "orders", "OrderService",
                        "com.example.OrderServiceTest", "OrderService process test", TEST_PATH)),
                "generation-040");

        List<RankedResult> results = search.search("OrderService", null, null, DEFAULT_CONTROLS);

        assertThat(results.get(1).score()).isCloseTo(0.7, within(0.001));
    }

    @Test
    void configuredFactorOfOneEliminatesDeranking() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService process", PROD_PATH),
                artifact("java.class:com.example.OrderServiceTest", "java.class", "orders", "OrderService",
                        "com.example.OrderServiceTest", "OrderService process test", TEST_PATH)),
                "generation-040");
        search.configure(profileWithFactor(1.0), d -> {});

        List<RankedResult> results = search.search("OrderService", null, null, DEFAULT_CONTROLS);

        double prodScore = results.get(0).score();
        double testScore = results.get(1).score();
        assertThat(prodScore).isCloseTo(1.0, within(0.001));
        assertThat(testScore).isCloseTo(1.0, within(0.001));
    }

    @Test
    void configuredFactorOfZeroPointThreeIsAppliedExactly() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService process", PROD_PATH),
                artifact("java.class:com.example.OrderServiceTest", "java.class", "orders", "OrderService",
                        "com.example.OrderServiceTest", "OrderService process test", TEST_PATH)),
                "generation-040");
        search.configure(profileWithFactor(0.3), d -> {});

        List<RankedResult> results = search.search("OrderService", null, null, DEFAULT_CONTROLS);

        assertThat(results.get(0).score() / results.get(1).score()).isCloseTo(1.0 / 0.3, within(0.001));
    }

    @Test
    void bm25FallbackPathAppliesDerankingMultiplierToTestScopeArtifact() {
        // FR-008 requires the deranking multiplier to apply on the BM25
        // fallback path too. This test uses a query that does NOT match
        // nameNormalized (so the probe excludes the artifact and BM25 runs)
        // and asserts the BM25 score is multiplied by 0.7 for a test-scope
        // artifact.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.UtilTest", "java.class", "util", "UtilTest",
                        "com.example.UtilTest", "helper coverage routine",
                        "module/src/test/java/com/example/UtilTest.java")),
                "generation-040");

        List<RankedResult> results = search.search("coverage", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).matchPhase()).isEqualTo(io.effective.retrieval.core.api.model.MatchPhase.BM25);
        // Single-doc BM25 normalizes to 1.0, then deranking applies → 0.7.
        assertThat(results.get(0).score()).isCloseTo(0.7, within(0.001));
    }

    @Test
    void unknownSubkeyUnderSearchIsSilentlyIgnored() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderServiceTest", "java.class", "orders", "OrderService",
                        "com.example.OrderServiceTest", "OrderService process test", TEST_PATH)),
                "generation-040");
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("search", Map.of("unknownKey", 42)), List.of(), Map.of(), null);
        java.util.List<Diagnostic> sink = new java.util.ArrayList<>();
        search.configure(profile, sink::add);

        List<RankedResult> results = search.search("OrderService", null, null, DEFAULT_CONTROLS);

        assertThat(sink).isEmpty();
        // Default factor applies (no override key).
        assertThat(results.get(0).score()).isCloseTo(0.7, within(0.001));
    }

    private static ProjectProfile profileWithFactor(double factor) {
        return new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("search", Map.of("testDerankingFactor", factor)), List.of(), Map.of(), null);
    }
}
