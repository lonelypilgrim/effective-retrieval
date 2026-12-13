package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T022 (US3, C-1, FR-005) — impact-radius tests are the call-evidence tests of each radius node's
 * coverage, AFTER subtracting the subject's own direct tiers; confidence = weaker of (radius link, coverage
 * link); extendedTests adds these and never repeats a directEvidenceTests test.
 */
class RecommendTestsReadModelImpactRadiusTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";

    /**
     * M's 1-hop reverse radius node = Caller#use(). Caller is covered (call-evidence) by test Trad (via
     * Trad's sibling calling Caller). So Trad covers M at impact-radius. A separate direct test Tdir covers M
     * directly — it must NOT also appear as impact-radius.
     */
    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder()
                .method(M, "save")
                .method("java.method:org.x.Caller#use()", "use")
                // direct test of M.
                .method("java.method:org.x.Tdir#t", "t")
                .testMethod("test.junit.method:org.x.Tdir#t", "t", "api/src/test/java/org/x/Tdir.java")
                .link("java.method:org.x.Tdir#t", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Tdir#t", "java.method:org.x.Tdir#t",
                        "same_method_as", Confidence.EXACT)
                // radius test of M (covers the caller).
                .method("java.method:org.x.Trad#t", "t")
                .testMethod("test.junit.method:org.x.Trad#t", "t", "api/src/test/java/org/x/Trad.java")
                .link("java.method:org.x.Trad#t", "java.method:org.x.Caller#use()", "calls",
                        Confidence.HEURISTIC)
                .link("test.junit.method:org.x.Trad#t", "java.method:org.x.Trad#t",
                        "same_method_as", Confidence.EXACT)
                // the radius edge: Caller calls M (INFERRED).
                .link("java.method:org.x.Caller#use()", M, "calls", Confidence.INFERRED)
                .build();
    }

    @Test
    void impactRadiusSurfacesNewTestsAfterSubtractingDirectTiers() {
        RecommendTestsResult r = model.recommend(graph(), List.of(M), true, 50);
        assertThat(r.directEvidenceTests()).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:org.x.Tdir#t");
        assertThat(r.extendedTests()).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:org.x.Trad#t");
        // Tdir (direct) is NOT repeated in extendedTests.
        assertThat(r.extendedTests()).extracting(RecommendedTest::testId)
                .doesNotContain("test.junit.method:org.x.Tdir#t");
    }

    @Test
    void impactRadiusConfidenceIsWeakerOfRadiusAndCoverageLinks() {
        // radius link Caller->M is INFERRED; coverage link Trad->Caller is HEURISTIC. weaker = HEURISTIC.
        RecommendTestsResult r = model.recommend(graph(), List.of(M), true, 50);
        RecommendedTest rad = r.extendedTests().get(0);
        assertThat(rad.tier()).isEqualTo(Tier.IMPACT_RADIUS);
        assertThat(rad.confidence()).isEqualTo("HEURISTIC");
        assertThat(rad.coversArtifacts().get(0).artifactId()).isEqualTo(M);
        assertThat(rad.coversArtifacts().get(0).tier()).isEqualTo(Tier.IMPACT_RADIUS);
    }
}
