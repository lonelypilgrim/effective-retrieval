package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T019 (US4, FR-009) — within a tier, tests are ordered coversArtifacts.size() DESC → confidence
 * rank → testId ASC. The fat-integration-test pathology (a giant test ranking first) is acknowledged/accepted.
 */
class RecommendTestsReadModelRankingTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String A = "java.method:org.x.Svc#a()";
    private static final String B = "java.method:org.x.Svc#b()";

    @Test
    void withinTierCoversDescThenConfidenceThenTestIdAsc() {
        // Tfat covers A+B (2). Tinf covers A only (1, INFERRED). Theur covers A only (1, HEURISTIC).
        // Order: Tfat (2 covers) → Tinf (1, INFERRED) → Theur (1, HEURISTIC).
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(A, "a").method(B, "b")
                .method("java.method:org.x.Tfat#t", "t")
                .testMethod("test.junit.method:org.x.Tfat#t", "t", "api/src/test/java/org/x/Tfat.java")
                .method("java.method:org.x.Tinf#t", "t")
                .testMethod("test.junit.method:org.x.Tinf#t", "t", "api/src/test/java/org/x/Tinf.java")
                .method("java.method:org.x.Theur#t", "t")
                .testMethod("test.junit.method:org.x.Theur#t", "t", "api/src/test/java/org/x/Theur.java")
                .link("java.method:org.x.Tfat#t", A, "calls", Confidence.INFERRED)
                .link("java.method:org.x.Tfat#t", B, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Tfat#t", "java.method:org.x.Tfat#t",
                        "same_method_as", Confidence.EXACT)
                .link("java.method:org.x.Tinf#t", A, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Tinf#t", "java.method:org.x.Tinf#t",
                        "same_method_as", Confidence.EXACT)
                .link("java.method:org.x.Theur#t", A, "calls", Confidence.HEURISTIC)
                .link("test.junit.method:org.x.Theur#t", "java.method:org.x.Theur#t",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(A, B), false, 50);
        assertThat(r.directEvidenceTests()).extracting(RecommendedTest::testId).containsExactly(
                "test.junit.method:org.x.Tfat#t",
                "test.junit.method:org.x.Tinf#t",
                "test.junit.method:org.x.Theur#t");
    }

    @Test
    void testIdAscTieBreaksEqualCoversAndConfidence() {
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(A, "a")
                .method("java.method:org.x.Zebra#t", "t")
                .testMethod("test.junit.method:org.x.Zebra#t", "t", "api/src/test/java/org/x/Zebra.java")
                .method("java.method:org.x.Alpha#t", "t")
                .testMethod("test.junit.method:org.x.Alpha#t", "t", "api/src/test/java/org/x/Alpha.java")
                .link("java.method:org.x.Zebra#t", A, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Zebra#t", "java.method:org.x.Zebra#t",
                        "same_method_as", Confidence.EXACT)
                .link("java.method:org.x.Alpha#t", A, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Alpha#t", "java.method:org.x.Alpha#t",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(A), false, 50);
        assertThat(r.directEvidenceTests()).extracting(RecommendedTest::testId).containsExactly(
                "test.junit.method:org.x.Alpha#t", "test.junit.method:org.x.Zebra#t");
    }
}
