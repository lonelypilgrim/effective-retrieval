package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T024 (US3, FR-015) — {@code includeExtended=false} omits/empties extendedTests/impact-radius;
 * the rest of the response (directEvidenceTests, gaps, caveat) is unaffected; the reverse helper is NOT walked.
 */
class RecommendTestsReadModelIncludeExtendedTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";

    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder()
                .method(M, "save")
                .method("java.method:org.x.Caller#use()", "use")
                .method("java.method:org.x.Tdir#t", "t")
                .testMethod("test.junit.method:org.x.Tdir#t", "t", "api/src/test/java/org/x/Tdir.java")
                .method("java.method:org.x.Trad#t", "t")
                .testMethod("test.junit.method:org.x.Trad#t", "t", "api/src/test/java/org/x/Trad.java")
                .link("java.method:org.x.Tdir#t", M, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.Tdir#t", "java.method:org.x.Tdir#t",
                        "same_method_as", Confidence.EXACT)
                .link("java.method:org.x.Trad#t", "java.method:org.x.Caller#use()", "calls",
                        Confidence.INFERRED)
                .link("test.junit.method:org.x.Trad#t", "java.method:org.x.Trad#t",
                        "same_method_as", Confidence.EXACT)
                .link("java.method:org.x.Caller#use()", M, "calls", Confidence.INFERRED)
                .build();
    }

    @Test
    void extendedFalseOmitsImpactRadiusButKeepsDirect() {
        RecommendTestsResult off = model.recommend(graph(), List.of(M), false, 50);
        assertThat(off.extendedTests()).isEmpty();
        assertThat(off.directEvidenceTests()).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:org.x.Tdir#t");
        assertThat(off.radiusTruncated()).isFalse();
        assertThat(off.caveat()).isNotBlank();

        RecommendTestsResult on = model.recommend(graph(), List.of(M), true, 50);
        assertThat(on.extendedTests()).isNotEmpty();
        // direct partition identical regardless of includeExtended.
        assertThat(on.directEvidenceTests()).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:org.x.Tdir#t");
    }
}
