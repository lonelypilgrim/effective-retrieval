package io.effective.retrieval.core.runtime.recommendtests;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 — partition invariants across a MULTI-subject change-set: a test that is direct-evidence for
 * subject A and would otherwise be impact-radius for subject B appears ONCE in directEvidenceTests (banner =
 * the stronger direct tier), NEVER duplicated into extendedTests; a banner-impact-radius test lives only in
 * extendedTests; the partition is byte-deterministic across the two subjects' order.
 */
class RecommendTestsReadModelPartitionTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String A = "java.method:org.x.Svc#a()";
    private static final String B = "java.method:org.x.Svc#b()";

    /**
     * Test T covers A directly (call-evidence) AND covers B via impact-radius (T covers Caller, Caller calls
     * B). T must appear ONCE in directEvidenceTests (banner call-evidence), never also in extendedTests.
     */
    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder()
                .method(A, "a").method(B, "b")
                .method("java.method:org.x.Caller#use()", "use")
                .method("java.method:org.x.T#t", "t")
                .testMethod("test.junit.method:org.x.T#t", "t", "api/src/test/java/org/x/T.java")
                .link("java.method:org.x.T#t", A, "calls", Confidence.INFERRED)
                .link("java.method:org.x.T#t", "java.method:org.x.Caller#use()", "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.T#t", "java.method:org.x.T#t", "same_method_as",
                        Confidence.EXACT)
                .link("java.method:org.x.Caller#use()", B, "calls", Confidence.INFERRED)
                .build();
    }

    @Test
    void directEvidenceTestNotDuplicatedIntoExtended() {
        RecommendTestsResult r = model.recommend(graph(), List.of(A, B), true, 50);
        assertThat(r.directEvidenceTests()).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:org.x.T#t");
        assertThat(r.extendedTests()).isEmpty();
        // the single row carries BOTH A (call-evidence) and B (impact-radius) per-entry.
        RecommendedTest t = r.directEvidenceTests().get(0);
        assertThat(t.coversArtifacts()).extracting(CoversEntry::artifactId).containsExactly(A, B);
        assertThat(t.coversArtifacts()).extracting(CoversEntry::tier)
                .containsExactly(Tier.CALL_EVIDENCE, Tier.IMPACT_RADIUS);
    }

    @Test
    void testPartitionsAreOrderInvariantAcrossSubjectOrder() throws Exception {
        // The change-set ECHO legitimately reflects input order, but the recommendation PARTITIONS (the test
        // rows + per-entry covers, sorted) must be byte-equal regardless of the change-set member order.
        RecommendTestsResult ab = model.recommend(graph(), List.of(A, B), true, 50);
        RecommendTestsResult ba = model.recommend(graph(), List.of(B, A), true, 50);
        assertThat(JSON.writeValueAsBytes(ba.directEvidenceTests()))
                .isEqualTo(JSON.writeValueAsBytes(ab.directEvidenceTests()));
        assertThat(JSON.writeValueAsBytes(ba.extendedTests()))
                .isEqualTo(JSON.writeValueAsBytes(ab.extendedTests()));
        assertThat(JSON.writeValueAsBytes(ba.coverageGaps()))
                .isEqualTo(JSON.writeValueAsBytes(ab.coverageGaps()));
    }
}
