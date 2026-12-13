package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T026 (US2, TQ items 4/5, FR-011/FR-013) — per-artifact coverage gaps with the exact reason enum;
 * all-gaps stays {@code ok} with empty test sets + the mandatory caveat (never an error envelope).
 */
class RecommendTestsReadModelGapsTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder()
                .method("java.method:org.x.Bare#m()", "m")                 // coverable, no test → no-test-link
                .clazz("java.class:org.x.BareClass", "BareClass")          // coverable class, no test
                .artifact("db.table:T", "db.table", "T", "schema.xml")     // unsupported kind
                .artifact("config.property:p", "config.property", "p", "app.props") // unsupported kind
                .build();
    }

    @Test
    void coverableKindWithNoTestPathIsNoTestLink() {
        RecommendTestsResult r = model.recommend(graph(), List.of("java.method:org.x.Bare#m()"), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.coverageGaps()).extracting(CoverageGap::artifactId)
                .containsExactly("java.method:org.x.Bare#m()");
        assertThat(r.coverageGaps().get(0).reason()).isEqualTo("no-test-link");
    }

    @Test
    void unknownIdIsNotIndexedAndUnsupportedKindIsKindNotCoverable() {
        RecommendTestsResult r = model.recommend(graph(),
                List.of("java.method:org.x.Ghost#g()", "db.table:T", "config.property:p"), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.coverageGaps()).extracting(CoverageGap::artifactId, CoverageGap::reason)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("java.method:org.x.Ghost#g()", "not-indexed"),
                        org.assertj.core.groups.Tuple.tuple("db.table:T", "kind-not-coverable"),
                        org.assertj.core.groups.Tuple.tuple("config.property:p", "kind-not-coverable"));
    }

    @Test
    void allGapsResultStaysOkWithEmptySetsAndCaveat() {
        RecommendTestsResult r = model.recommend(graph(),
                List.of("java.method:org.x.Bare#m()", "db.table:T"), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.directEvidenceTests()).isEmpty();
        assertThat(r.extendedTests()).isEmpty();
        assertThat(r.coverageGaps()).hasSize(2);
        assertThat(r.caveat()).isNotBlank();
    }

    @Test
    void mixedCoveredAndGapInSameOkResponse() {
        // a covered method + a zero-coverage method → both in one ok response (gaps are per-artifact).
        String covered = "java.method:org.x.Svc#save(P)";
        GraphSnapshot g = RecommendTestsFixtures.builder()
                .method(covered, "save")
                .method("java.method:org.x.SvcTest#t", "t")
                .testMethod("test.junit.method:org.x.SvcTest#t", "t", "api/src/test/java/org/x/SvcTest.java")
                .link("java.method:org.x.SvcTest#t", covered, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#t", "java.method:org.x.SvcTest#t",
                        "same_method_as", Confidence.EXACT)
                .method("java.method:org.x.Bare#m()", "m")
                .build();
        RecommendTestsResult r = model.recommend(g, List.of(covered, "java.method:org.x.Bare#m()"), false, 50);
        assertThat(r.directEvidenceTests()).hasSize(1);
        assertThat(r.coverageGaps()).extracting(CoverageGap::artifactId)
                .containsExactly("java.method:org.x.Bare#m()");
    }
}
