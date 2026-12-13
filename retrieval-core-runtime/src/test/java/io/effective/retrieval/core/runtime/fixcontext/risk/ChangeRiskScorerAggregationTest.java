package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T009 / gate-2 C-1/C-2 CRITICAL) — the max-of-weighted-axes aggregation: per-axis weighted =
 * {@code min(100, score × w / 10000)}; {@code overall.score = max}; {@code overall.band = band(max)}; a
 * zero-evidence axis NEVER deflates a high one; {@code dominantAxis} = the max axis with the FIXED tie order
 * testGap/blastRadius/dataRisk/uncertainty; the I-4 re-weight (downweight blast → dataRisk dominates, band
 * demotes).
 */
class ChangeRiskScorerAggregationTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();

    /** savePatient shape: blast 75 + dataRisk 0 → HIGH, dominantAxis blastRadius (zero axis does not deflate). */
    @Test
    void zeroEvidenceAxisDoesNotDeflateHighAxis() {
        ScorerInputs in = new ScorerInputs(1, 0, 42, false, false, false,
                RiskFixtures.inferredCallers(42), List.of(), 0);
        RiskBlock block = scorer.score(in, ChangeRiskWeights.DEFAULT, List.of());
        assertThat(block.overall().score()).isEqualTo(75);
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(block.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
    }

    /** Obs#setPerson shape: blast 100 + dataRisk 50 → max 100 blastRadius under DEFAULT weights. */
    @Test
    void defaultWeightsDominantAxisIsTheMaxAxis() {
        ScorerInputs in = new ScorerInputs(1, 0, 127, false, true, false,
                RiskFixtures.inferredCallers(127), List.of(), 0);
        RiskBlock block = scorer.score(in, ChangeRiskWeights.DEFAULT, List.of());
        assertThat(block.overall().score()).isEqualTo(100);
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(block.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
    }

    /** I-4 re-weight: blast weight 3000 → blast weighted 30 < dataRisk 50 → dominantAxis dataRisk, band MEDIUM. */
    @Test
    void reweightFlipsDominantAxisAndDemotesBand() {
        ScorerInputs in = new ScorerInputs(1, 0, 127, false, true, false,
                RiskFixtures.inferredCallers(127), List.of(), 0);
        ChangeRiskWeights reweighted = new ChangeRiskWeights(10000, 3000, 10000, 10000);
        RiskBlock block = scorer.score(in, reweighted, List.of());
        // blast weighted = min(100, 100 × 3000 / 10000) = 30; dataRisk weighted = 50 → max 50.
        assertThat(block.overall().score()).isEqualTo(50);
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(block.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(block.weights()).containsEntry(ChangeRiskCodes.AXIS_BLAST_RADIUS, 3000);
    }

    /** Tie order: equal-max axes resolve to the FIRST in testGap/blastRadius/dataRisk/uncertainty. */
    @Test
    void tieBreakResolvesToFirstAxisInFixedOrder() {
        // testGap 50 (uncovered) and blastRadius 50 (8 callers) tie at weighted 50 → testGap wins (first).
        ScorerInputs in = new ScorerInputs(0, 0, 8, false, false, false,
                RiskFixtures.inferredCallers(8), List.of(), 0);
        RiskBlock block = scorer.score(in, ChangeRiskWeights.DEFAULT, List.of());
        assertThat(block.overall().score()).isEqualTo(50);
        assertThat(block.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_TEST_GAP);
    }

    /** All-axes-zero → overall LOW, basis present, weights echoed. */
    @Test
    void allAxesZeroIsLowWithBasis() {
        ScorerInputs in = new ScorerInputs(1, 0, 0, false, false, false, List.of(), List.of(), 0);
        RiskBlock block = scorer.score(in, ChangeRiskWeights.DEFAULT, List.of());
        assertThat(block.overall().score()).isZero();
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
        assertThat(block.basis()).isEqualTo(RiskBlock.BASIS).isNotBlank();
        assertThat(block.weights()).containsEntry(ChangeRiskCodes.AXIS_TEST_GAP, 10000);
    }

    /** Band thresholds are integer compares at 33/34 and 66/67. */
    @Test
    void bandThresholdsAreExactIntegerCompares() {
        assertThat(ChangeRiskScorer.band(33)).isEqualTo(ChangeRiskCodes.BAND_LOW);
        assertThat(ChangeRiskScorer.band(34)).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(ChangeRiskScorer.band(66)).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(ChangeRiskScorer.band(67)).isEqualTo(ChangeRiskCodes.BAND_HIGH);
    }
}
