package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T018 (US4, TQ items 2/7, gate-2 I2) — multi-artifact dedup with per-entry tiers: a test covering
 * N change-set members appears ONCE listing all N; a test holding call-evidence for A and impact-radius for B
 * appears ONCE banner=call-evidence with per-entry {A:call-evidence, B:impact-radius}; the two-method
 * call-evidence union dedupes by testId.
 */
class RecommendTestsReadModelDedupTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String A = "java.method:org.x.Svc#a()";
    private static final String B = "java.method:org.x.Svc#b()";
    private static final String C = "java.method:org.x.Svc#c()";
    private static final String CLS = "java.class:org.x.Svc";

    /** One test (via a single sibling) calls all of a/b/c. */
    @Test
    void oneTestCoveringThreeMembersAppearsOnceListingAllThree() {
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(A, "a").method(B, "b").method(C, "c").clazz(CLS, "Svc")
                .method("java.method:org.x.SvcTest#all", "all")
                .testMethod("test.junit.method:org.x.SvcTest#all", "all",
                        "api/src/test/java/org/x/SvcTest.java")
                .link("java.method:org.x.SvcTest#all", A, "calls", Confidence.INFERRED)
                .link("java.method:org.x.SvcTest#all", B, "calls", Confidence.INFERRED)
                .link("java.method:org.x.SvcTest#all", C, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#all", "java.method:org.x.SvcTest#all",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(A, B, C), false, 50);
        assertThat(r.directEvidenceTests()).hasSize(1);
        RecommendedTest t = r.directEvidenceTests().get(0);
        assertThat(t.coversArtifacts()).extracting(CoversEntry::artifactId).containsExactly(A, B, C);
        assertThat(t.coversArtifacts()).extracting(CoversEntry::tier)
                .containsExactly(Tier.CALL_EVIDENCE, Tier.CALL_EVIDENCE, Tier.CALL_EVIDENCE);
        assertThat(t.coversCount()).isEqualTo(3);
        assertThat(t.tier()).isEqualTo(Tier.CALL_EVIDENCE);
    }

    @Test
    void callEvidenceForAAndImpactRadiusForBBannerIsCallEvidenceWithPerEntryTiers() {
        // T calls A directly (call-evidence on A). T also calls Caller, which calls B → B's 1-hop reverse
        // radius includes Caller; expanding Caller's coverage reaches T → impact-radius on B.
        // To make B's radius reach T, T must cover a radius node of B. Set: B <-calls- Caller; Caller is in
        // B's reverse radius; coverage(Caller) is reached by test T2 (call-evidence). So T2 covers B via radius.
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(A, "a").method(B, "b").clazz(CLS, "Svc")
                .method("java.method:org.x.Caller#use()", "use")
                // T2 covers A (call-evidence) AND covers Caller (call-evidence) → B via impact-radius.
                .method("java.method:org.x.T2#t", "t")
                .testMethod("test.junit.method:org.x.T2#t", "t", "api/src/test/java/org/x/T2.java")
                .link("java.method:org.x.T2#t", A, "calls", Confidence.INFERRED)
                .link("java.method:org.x.T2#t", "java.method:org.x.Caller#use()", "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.T2#t", "java.method:org.x.T2#t",
                        "same_method_as", Confidence.EXACT)
                // B's reverse radius: Caller calls B.
                .link("java.method:org.x.Caller#use()", B, "calls", Confidence.INFERRED)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(A, B), true, 50);
        // T2 appears once: banner call-evidence (for A), per-entry [A:call-evidence, B:impact-radius].
        List<RecommendedTest> all = new java.util.ArrayList<>(r.directEvidenceTests());
        all.addAll(r.extendedTests());
        List<RecommendedTest> t2 = all.stream()
                .filter(t -> t.testId().equals("test.junit.method:org.x.T2#t")).toList();
        assertThat(t2).hasSize(1);
        RecommendedTest t = t2.get(0);
        assertThat(t.tier()).isEqualTo(Tier.CALL_EVIDENCE);
        assertThat(t.coversArtifacts()).extracting(CoversEntry::artifactId).containsExactly(A, B);
        assertThat(t.coversArtifacts().stream().filter(e -> e.artifactId().equals(A)).findFirst()
                .orElseThrow().tier()).isEqualTo(Tier.CALL_EVIDENCE);
        assertThat(t.coversArtifacts().stream().filter(e -> e.artifactId().equals(B)).findFirst()
                .orElseThrow().tier()).isEqualTo(Tier.IMPACT_RADIUS);
        // a banner=call-evidence test lives in directEvidenceTests (not extendedTests).
        assertThat(r.directEvidenceTests()).contains(t);
    }

    @Test
    void twoMethodUnionDedupesByTestId() {
        // One test covers both A and B (call-evidence on each) → one row listing both.
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(A, "a").method(B, "b").clazz(CLS, "Svc")
                .method("java.method:org.x.SvcTest#both", "both")
                .testMethod("test.junit.method:org.x.SvcTest#both", "both",
                        "api/src/test/java/org/x/SvcTest.java")
                .link("java.method:org.x.SvcTest#both", A, "calls", Confidence.INFERRED)
                .link("java.method:org.x.SvcTest#both", B, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#both", "java.method:org.x.SvcTest#both",
                        "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(A, B), false, 50);
        assertThat(r.directEvidenceTests()).hasSize(1);
        assertThat(r.directEvidenceTests().get(0).coversArtifacts()).extracting(CoversEntry::artifactId)
                .containsExactly(A, B);
    }
}
