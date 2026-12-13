package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T030, R4 tie, FR-012/SC-004) — re-composing over the same snapshot yields an {@code equals}
 * block with a fixed order, even under an evidence-id TIE (two constraints, same code, overlapping
 * primary-evidence id) with insertion order shuffled.
 */
class DeterminismTest {

    private static GraphSnapshot snapshot() {
        return NegativeFixtures.builder()
                .add("java.method:s", "java.method", "s", "S.java", 1)
                .buildNoUnboundedScan();
    }

    private static Artifact subject(GraphSnapshot snapshot) {
        return snapshot.artifact("java.method:s").orElseThrow();
    }

    /** Two constraints, same code, OVERLAPPING primary-evidence id — broken only by the full tuple tie-break. */
    private static List<RawConstraint> tiedRaws(boolean reversed) {
        // c1 evidence tuple: [shared, a]; c2 evidence tuple: [shared, b]. Same primary id "shared".
        RawConstraint c1 = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(
                                new ConstraintEvidence("mybatis.statement", "shared", "x.xml", 1, null),
                                Confidence.EXACT),
                        new RawConstraint.Fact(
                                new ConstraintEvidence("mybatis.statement", "zzz_a", "x.xml", 2, null),
                                Confidence.EXACT)));
        RawConstraint c2 = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(
                                new ConstraintEvidence("mybatis.statement", "shared", "x.xml", 1, null),
                                Confidence.EXACT),
                        new RawConstraint.Fact(
                                new ConstraintEvidence("mybatis.statement", "zzz_b", "x.xml", 3, null),
                                Confidence.EXACT)));
        List<RawConstraint> raws = new ArrayList<>(List.of(c1, c2));
        if (reversed) {
            java.util.Collections.reverse(raws);
        }
        return raws;
    }

    private static NegativeConstraintsBlock compose(boolean reversed) {
        GraphSnapshot snapshot = snapshot();
        return new NegativeConstraintsReadModel(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, tiedRaws(reversed))))
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT, null, null);
    }

    @Test
    void blocksAreEqualUnderShuffledInsertionOrderEvenWithEvidenceIdTie() {
        NegativeConstraintsBlock forward = compose(false);
        NegativeConstraintsBlock reverse = compose(true);
        assertThat(forward).isEqualTo(reverse);
        // The tie-break orders [shared, zzz_a] before [shared, zzz_b]: the second-evidence id decides.
        assertThat(forward.constraints().get(0).evidence().get(1).id()).isEqualTo("zzz_a");
        assertThat(forward.constraints().get(1).evidence().get(1).id()).isEqualTo("zzz_b");
    }

    @Test
    void reComposingTheSameSnapshotIsIdempotent() {
        assertThat(compose(false)).isEqualTo(compose(false));
    }

    /**
     * I-1 — an EXACT+MANUAL constraint (both certain, weight 2) must derive a DETERMINISTIC band regardless of
     * fact insertion order. The weakest-band weight tie is broken by the band ordinal (EXACT before MANUAL), so
     * the block is {@code equals} under a shuffled EXACT/MANUAL order (FR-012/SC-004). Before the I-1 fix the
     * first-seen fact's band leaked → the two orders produced DIFFERENT confidences and the blocks differed.
     */
    private static NegativeConstraintsBlock composeMixedBand(boolean manualFirst) {
        GraphSnapshot snapshot = snapshot();
        RawConstraint.Fact exact = new RawConstraint.Fact(
                new ConstraintEvidence("mybatis.statement", "ex", "x.xml", 1, null), Confidence.EXACT);
        RawConstraint.Fact manual = new RawConstraint.Fact(
                new ConstraintEvidence("mybatis.statement", "man", "x.xml", 2, null), Confidence.MANUAL);
        List<RawConstraint.Fact> facts = manualFirst ? List.of(manual, exact) : List.of(exact, manual);
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r", facts);
        return new NegativeConstraintsReadModel(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT, null, null);
    }

    @Test
    void exactManualBandIsInsertionOrderIndependentAndPrefersExact() {
        NegativeConstraintsBlock exactFirst = composeMixedBand(false);
        NegativeConstraintsBlock manualFirst = composeMixedBand(true);
        assertThat(exactFirst).isEqualTo(manualFirst);
        // The deterministic tie-break prefers EXACT over MANUAL regardless of which fact came first.
        assertThat(exactFirst.constraints().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(manualFirst.constraints().get(0).confidence()).isEqualTo(Confidence.EXACT);
    }
}
