package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T023 / FR-006/FR-009/G2-C1/G2.5-M1, OBSERVABILITY-ONLY) — coverage emits a degenerate-basis
 * {@link PackingEvidence} on its EXISTING count-cap truncation WITHOUT changing the kept set or order; the
 * basis is NEVER {@code "multiplicity"} (coverage multiplicity is structurally 1); {@code topDropped[].score}
 * is the dropped entry's integer {@code confidenceRank}; a non-truncating coverage has NO packingEvidence.
 */
class TestCoveragePackingEvidenceTest {

    private final TestCoverageReadModel model = new TestCoverageReadModel();
    private static final String SUBJECT = "java.method:com.example.Svc#run()";

    /** Build a covered_by fixture: {@code n} covering tests via {@code calls} edges, with the given band. */
    private static GraphSnapshot coveredBy(int n, Confidence band, boolean mixBands) {
        CoverageFixtures.Builder b = CoverageFixtures.builder()
                .add(SUBJECT, "java.method", "run");
        for (int i = 0; i < n; i++) {
            String t = String.format("test.junit.method:com.example.SvcTest#t%03d()", i);
            b.add(t, "test.junit.method", "t" + i);
            Confidence c = mixBands && i % 2 == 0 ? Confidence.HEURISTIC : band;
            b.calls(t, SUBJECT, c);
        }
        return b.build();
    }

    @Test
    void coverageTruncationEmitsDegenerateConfidenceBasisKeptSetUnchanged() {
        // 120 covering tests across TWO confidence bands (cap 100) → kept 100 in the existing
        // (evidenceRank, confidenceRank, targetId) order, plus a degenerate "confidence" packingEvidence.
        GraphSnapshot snapshot = coveredBy(120, Confidence.EXACT, true);
        TestCoverageView view = model.coverage(snapshot, SUBJECT);
        assertThat(view.entries()).hasSize(100);
        assertThat(view.truncated()).isTrue();
        PackingEvidence ev = view.packingEvidence();
        assertThat(ev).isNotNull();
        assertThat(ev.scoreBasis()).isEqualTo("confidence"); // NEVER "multiplicity"
        assertThat(ev.kept()).isEqualTo(100);
        assertThat(ev.dropped()).isEqualTo(view.omittedCount());
        assertThat(ev.byteTrimmed()).isZero();
        // topDropped scores are confidenceRanks (0/1/2), NOT fabricated P, NOT 0-only.
        assertThat(ev.topDropped()).isNotEmpty();
        assertThat(ev.topDropped()).allSatisfy(d -> assertThat(d.score()).isBetween(0, 2));
        // kept set + order are the SAME as a pre-156 run would produce (no reorder): sorted by the existing key.
        assertThat(view.entries()).isSortedAccordingTo(
                java.util.Comparator.comparingInt((CoverageEntry e) -> e.evidence().equals("call-evidence") ? 0 : 1)
                        .thenComparingInt(e -> rank(e.confidence()))
                        .thenComparing(CoverageEntry::targetId));
    }

    @Test
    void singleBandTruncationEmitsNoneBasisWithoutBoundaryScores() {
        // 120 covering tests, ALL one band → scoreBasis "none", minKeptScore/maxDroppedScore omitted.
        GraphSnapshot snapshot = coveredBy(120, Confidence.INFERRED, false);
        TestCoverageView view = model.coverage(snapshot, SUBJECT);
        PackingEvidence ev = view.packingEvidence();
        assertThat(ev).isNotNull();
        assertThat(ev.scoreBasis()).isEqualTo("none");
        assertThat(ev.minKeptScore()).isNull();
        assertThat(ev.maxDroppedScore()).isNull();
        assertThat(ev.dropped()).isEqualTo(20);
    }

    @Test
    void nonTruncatingCoverageHasNoPackingEvidence() {
        GraphSnapshot snapshot = coveredBy(40, Confidence.INFERRED, false);
        TestCoverageView view = model.coverage(snapshot, SUBJECT);
        assertThat(view.truncated()).isFalse();
        assertThat(view.packingEvidence()).isNull();
    }

    private static int rank(String c) {
        return switch (c) {
            case "EXACT" -> 0;
            case "INFERRED" -> 1;
            default -> 2;
        };
    }
}
