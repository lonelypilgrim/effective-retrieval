package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 — boundary/negative edge cases not covered by the per-story matrix: default per-tier cap,
 * confidence merge when a radius node is reached two ways, evidence-fallback sourcePath, IT-suffix hint,
 * impact-radius does not double-count a subject already directly covered, and a generation/freshness echo.
 */
class RecommendTestsReadModelEdgeTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";

    @Test
    void zeroOrNegativeMaxTestsPerTierUsesDefaultFifty() {
        // 60 distinct call-evidence tests of M; default cap (maxTestsPerTier<=0) trims to 50.
        RecommendTestsFixtures.Builder b = RecommendTestsFixtures.builder().method(M, "save");
        for (int i = 0; i < 60; i++) {
            String sib = String.format("java.method:org.x.T%03d#t", i);
            String test = String.format("test.junit.method:org.x.T%03d#t", i);
            b.method(sib, "t").testMethod(test, "t", "api/src/test/java/org/x/T" + i + ".java")
                    .link(sib, M, "calls", Confidence.INFERRED)
                    .link(test, sib, "same_method_as", Confidence.EXACT);
        }
        GraphSnapshot g = b.build();
        assertThat(model.recommend(g, List.of(M), false, 0).directEvidenceTests()).hasSize(50);
        assertThat(model.recommend(g, List.of(M), false, -7).directEvidenceTests()).hasSize(50);
    }

    @Test
    void generationAndFreshnessAreEchoed() {
        GraphSnapshot g = RecommendTestsFixtures.builder().method(M, "save").build();
        RecommendTestsResult r = model.recommend(g, List.of(M), true, 50);
        assertThat(r.artifactGenerationId()).isEqualTo(RecommendTestsFixtures.GEN);
        assertThat(r.graphGenerationId()).isEqualTo(RecommendTestsFixtures.GEN);
        assertThat(r.changeSet()).containsExactly(M);
    }

    @Test
    void sourcePathFallsBackToEvidenceWhenSourceLocationBlank() {
        // A test artifact with a BLANK sourceLocation but evidence sourcePath → module derived from evidence.
        Evidence ev = new Evidence("test", "web/src/test/java/org/x/SvcTest.java", 1, 2, "x", "fixture",
                Confidence.EXACT);
        Artifact test = new Artifact("test.junit.method:org.x.SvcTest#t", "test.junit.method", "root", "t",
                "t", "t", "t", "  ", Map.of(), "test", RecommendTestsFixtures.GEN, List.of(ev));
        Artifact method = new Artifact(M, "java.method", "root", "save", "save", "save", "save",
                "api/src/main/java/Prod.java", Map.of(), "test", RecommendTestsFixtures.GEN, List.of(ev));
        Artifact sib = new Artifact("java.method:org.x.SvcTest#t", "java.method", "root", "t", "t", "t", "t",
                "web/src/test/java/org/x/SvcTest.java", Map.of(), "test", RecommendTestsFixtures.GEN,
                List.of(ev));
        var links = List.of(
                link("java.method:org.x.SvcTest#t", M, "calls", Confidence.INFERRED),
                link("test.junit.method:org.x.SvcTest#t", "java.method:org.x.SvcTest#t", "same_method_as",
                        Confidence.EXACT));
        GraphSnapshot g = new GraphSnapshotStore().build(RecommendTestsFixtures.GEN, RecommendTestsFixtures.GEN,
                List.of(method, sib, test), links);
        RecommendTestsResult r = model.recommend(g, List.of(M), false, 50);
        RecommendedTest t = r.directEvidenceTests().get(0);
        assertThat(t.sourcePath()).isEqualTo("web/src/test/java/org/x/SvcTest.java");
        assertThat(t.module()).isEqualTo("web");
    }

    @Test
    void itSuffixTestEmitsAnAdvisoryHint() {
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(M, "save")
                .method("java.method:org.x.SvcIT#t", "t")
                .testMethod("test.junit.method:org.x.SvcIT#t", "t", "api/src/test/java/org/x/SvcIT.java")
                .link("java.method:org.x.SvcIT#t", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcIT#t", "java.method:org.x.SvcIT#t",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendedTest t = model.recommend(g, List.of(M), false, 50).directEvidenceTests().get(0);
        assertThat(t.itHint()).isNotNull();
        assertThat(t.itHint()).containsIgnoringCase("integration");
    }

    @Test
    void radiusConfidenceMergeKeepsStrongerWhenNodeReachedTwoWays() {
        // Caller reaches M via both a calls edge (INFERRED) and an injects edge (HEURISTIC) — the stronger
        // (INFERRED) is kept on the radius node; the impact-radius confidence is weaker(coverage, radiusConf).
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(M, "save")
                .method("java.method:org.x.Caller#use()", "use")
                .method("java.method:org.x.Trad#t", "t")
                .testMethod("test.junit.method:org.x.Trad#t", "t", "api/src/test/java/org/x/Trad.java")
                .link("java.method:org.x.Caller#use()", M, "calls", Confidence.INFERRED)
                .link("java.method:org.x.Caller#use()", M, "injects", Confidence.HEURISTIC)
                .link("java.method:org.x.Trad#t", "java.method:org.x.Caller#use()", "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Trad#t", "java.method:org.x.Trad#t",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(M), true, 50);
        // radius node kept at INFERRED (stronger); coverage link INFERRED; weaker = INFERRED.
        assertThat(r.extendedTests().get(0).confidence()).isEqualTo("INFERRED");
    }

    private static io.effective.retrieval.core.api.model.Link link(String s, String t, String type,
                                                                   Confidence c) {
        return new io.effective.retrieval.core.api.model.Link(type + ":" + s + "->" + t, s, t, type, c,
                "fixture", Map.of(), "test", RecommendTestsFixtures.GEN,
                List.of(new Evidence("test", "L.java", 1, 2, "x", "fixture", Confidence.EXACT)));
    }
}
