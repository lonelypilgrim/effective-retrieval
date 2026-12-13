package io.effective.retrieval.core.runtime.recommendtests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T025 / FR-007/FR-009/G2-H2/G2.5-M1, OBSERVABILITY-ONLY) — recommend_tests emits a
 * degenerate-{@code scoreBasis} {@link PackingEvidence} on its EXISTING per-tier count-cap truncation WITHOUT
 * inserting P into {@code RANK_ORDER} (kept tiers + within-tier order UNCHANGED). The basis is NEVER
 * {@code "multiplicity"} (one entry per test); {@code topDropped[].score} is the dropped test's integer
 * {@code confidenceRank}; a non-truncating result has NO packingEvidence.
 */
class RecommendTestsPackingEvidenceTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();
    private static final String M = "java.method:org.x.Svc#save(P)";

    /** {@code n} direct call-evidence tests on M, with mixed confidence bands when {@code mix}. */
    private static GraphSnapshot directTests(int n, boolean mix) {
        RecommendTestsFixtures.Builder b = RecommendTestsFixtures.builder().method(M, "save");
        for (int i = 0; i < n; i++) {
            String test = String.format("test.junit.method:org.x.SvcTest%03d#t", i);
            b.testMethod(test, "t", "api/src/test/java/org/x/SvcTest" + i + ".java")
                    .link(test, M, "calls", mix && i % 2 == 0 ? Confidence.HEURISTIC : Confidence.INFERRED);
        }
        return b.build();
    }

    @Test
    void perTierTruncationEmitsDegenerateBasisRankOrderUnchanged() {
        // 60 direct call-evidence tests, mixed bands, per-tier cap 50 → 50 kept + degenerate "confidence" block.
        RecommendTestsResult r = model.recommend(directTests(60, true), List.of(M), true, 50);
        assertThat(r.truncated()).isTrue();
        assertThat(r.directEvidenceTests()).hasSize(50);
        PackingEvidence ev = r.packingEvidence();
        assertThat(ev).isNotNull();
        assertThat(ev.scoreBasis()).isEqualTo("confidence"); // NEVER "multiplicity"
        assertThat(ev.kept()).isEqualTo(50);
        assertThat(ev.dropped()).isEqualTo(r.omittedCount());
        assertThat(ev.byteTrimmed()).isZero();
        assertThat(ev.topDropped()).allSatisfy(d -> assertThat(d.score()).isBetween(0, 2));
        // RANK_ORDER unchanged: the kept tier is still sorted by the existing key (no P).
        assertThat(r.directEvidenceTests()).isSortedAccordingTo(RecommendedTest.RANK_ORDER);
    }

    @Test
    void singleBandTruncationEmitsNoneBasis() {
        RecommendTestsResult r = model.recommend(directTests(60, false), List.of(M), true, 50);
        PackingEvidence ev = r.packingEvidence();
        assertThat(ev).isNotNull();
        assertThat(ev.scoreBasis()).isEqualTo("none");
        assertThat(ev.minKeptScore()).isNull();
        assertThat(ev.maxDroppedScore()).isNull();
        assertThat(ev.dropped()).isEqualTo(10);
    }

    @Test
    void nonTruncatingResultHasNoPackingEvidence() {
        RecommendTestsResult r = model.recommend(directTests(20, false), List.of(M), true, 50);
        assertThat(r.truncated()).isFalse();
        assertThat(r.packingEvidence()).isNull();
    }
}
