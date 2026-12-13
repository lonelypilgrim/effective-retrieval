package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T016 (US1, TQ item 6, FR-014) — a covering test must be a DISTINCT {@code test.junit.method}; the
 * tool MUST NOT credit a test as covering its OWN {@code same_method_as} sibling, and a change-set member that
 * IS a {@code test.junit.method} resolves to a kind-not-coverable gap (only java.method/java.class are v1).
 */
class RecommendTestsReadModelSelfCoverageTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    @Test
    void testMethodSubjectIsKindNotCoverableNotSelfCovered() {
        // A test.junit.method id is not a v1 coverable kind → a gap, never "covered by itself".
        String testId = "test.junit.method:org.x.SvcTest#savesP";
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method("java.method:org.x.SvcTest#savesP", "savesP")
                .testMethod(testId, "savesP", "api/src/test/java/org/x/SvcTest.java")
                .link(testId, "java.method:org.x.SvcTest#savesP", "same_method_as", Confidence.EXACT)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(testId), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.directEvidenceTests()).isEmpty();
        assertThat(r.extendedTests()).isEmpty();
        assertThat(r.coverageGaps()).extracting(CoverageGap::artifactId).containsExactly(testId);
        assertThat(r.coverageGaps().get(0).reason()).isEqualTo("kind-not-coverable");
    }

    @Test
    void coveringArtifactsAreRestrictedToTestJunitMethod() {
        // A *Util java.method that calls M is NOT a test.junit.method → it must NOT appear as a covering test.
        String m = "java.method:org.x.Svc#save(P)";
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(m, "save")
                .method("java.method:org.x.Helper#assist()", "assist")
                .link("java.method:org.x.Helper#assist()", m, "calls", Confidence.INFERRED)
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(m), false, 50);
        assertThat(r.directEvidenceTests()).isEmpty();
        assertThat(r.coverageGaps()).extracting(CoverageGap::reason).containsExactly("no-test-link");
    }
}
