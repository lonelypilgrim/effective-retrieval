package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T031 (US5, FR-013) — a heterogeneous change-set (covered java.method + unsupported kind +
 * unknown id) stays {@code ok}, returns the covered method's tests AND two gaps, never a wholesale reject; an
 * unresolvable snapshot returns {@code recommend_tests.not_indexed} (the ONLY wholesale reject).
 */
class RecommendTestsReadModelToleranceTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String COVERED = "java.method:org.x.Svc#save(P)";

    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder()
                .method(COVERED, "save")
                .method("java.method:org.x.SvcTest#t", "t")
                .testMethod("test.junit.method:org.x.SvcTest#t", "t", "api/src/test/java/org/x/SvcTest.java")
                .artifact("db.table:T", "db.table", "T", "schema.xml")
                .link("java.method:org.x.SvcTest#t", COVERED, "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.SvcTest#t", "java.method:org.x.SvcTest#t",
                        "same_method_as", Confidence.EXACT)
                .build();
    }

    @Test
    void mixedChangeSetStaysOkWithPerArtifactGaps() {
        RecommendTestsResult r = model.recommend(graph(),
                List.of(COVERED, "db.table:T", "java.method:org.x.Ghost#g()"), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.directEvidenceTests()).extracting(RecommendedTest::testId)
                .containsExactly("test.junit.method:org.x.SvcTest#t");
        assertThat(r.coverageGaps()).extracting(CoverageGap::artifactId, CoverageGap::reason)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("db.table:T", "kind-not-coverable"),
                        org.assertj.core.groups.Tuple.tuple("java.method:org.x.Ghost#g()", "not-indexed"));
    }

    @Test
    void onlyNullSnapshotIsNotIndexedLoadedButEmptyIsHonestSuccess() {
        // Feature 235 (FR-003) re-baseline: only a truly unbound index (snapshot == null) is not_indexed
        // (191 I-A). A loaded-but-empty index (snapshot != null, artifactCount() == 0) flows to the normal
        // path: the requested id resolves to nothing → status ok with an honest per-artifact "not-indexed"
        // coverage gap — NOT a wholesale not_indexed reject (the re-index loop trap).
        assertThat(model.recommend(null, List.of(COVERED), true, 50).status())
                .isEqualTo("recommend_tests.not_indexed");

        GraphSnapshot empty = RecommendTestsFixtures.builder().build();
        RecommendTestsResult r = model.recommend(empty, List.of(COVERED), true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.coverageGaps()).extracting(CoverageGap::artifactId, CoverageGap::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(COVERED, "not-indexed"));
    }
}
