package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 — additional boundary / negative cases for the pure scorer not covered by the curve-cell sweep:
 * the entrypoint amplifier on a MID bucket; uncertainty edge-identity dedup ACROSS the caller AND callee lists;
 * covered-coverage overriding a naming-only signal; the weight {@code forAxis}/{@code asMap} surface.
 */
class ChangeRiskScorerEdgeTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();

    private SubScore axis(ScorerInputs in, String name) {
        return scorer.score(in, ChangeRiskWeights.DEFAULT, List.of()).subScores().stream()
                .filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void entrypointAddsTwentyFiveOnAMidBucketWithoutExceedingHundred() {
        // 30 callers → bucket 75; + 25 entrypoint → 100 (cap not hit until the sum would exceed 100).
        SubScore blast = axis(new ScorerInputs(1, 0, 30, true, false, false,
                RiskFixtures.inferredCallers(30), List.of(), 0), ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(blast.score()).isEqualTo(100);
        assertThat(blast.reasons()).contains(ChangeRiskCodes.MANY_CALLERS, ChangeRiskCodes.PUBLIC_ENTRYPOINT);

        // 8 callers → bucket 50; + 25 → 75.
        SubScore mid = axis(new ScorerInputs(1, 0, 8, true, false, false,
                RiskFixtures.inferredCallers(8), List.of(), 0), ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(mid.score()).isEqualTo(75);
    }

    @Test
    void uncertaintyDedupsTheSameTargetAcrossCallerAndCalleeLists() {
        // The SAME targetId appears as a HEURISTIC caller AND a HEURISTIC callee → counts ONCE (u = 1).
        String shared = "java.method:shared#m";
        Neighbor heurCaller = new Neighbor(shared, "java.method", "m", "HEURISTIC", "exact-member", 1, false);
        Neighbor heurCallee = new Neighbor(shared, "java.method", "m", "HEURISTIC",
                "declaring-class-fallback", 1, false);
        SubScore u = axis(new ScorerInputs(1, 0, 0, false, false, false,
                List.of(heurCaller), List.of(heurCallee), 0), ChangeRiskCodes.AXIS_UNCERTAINTY);
        assertThat(u.score()).isEqualTo(25); // u = 1, not 2
    }

    @Test
    void coveredCoverageWinsOverNamingOnly() {
        // callEvidenceCount > 0 → covered (0), even when namingOnlyCount is also > 0.
        SubScore testGap = axis(new ScorerInputs(2, 5, 0, false, false, false, List.of(), List.of(), 0),
                ChangeRiskCodes.AXIS_TEST_GAP);
        assertThat(testGap.score()).isZero();
        assertThat(testGap.reasons()).isEmpty();
    }

    @Test
    void weightsForAxisAndAsMapExposeEveryAxis() {
        ChangeRiskWeights w = new ChangeRiskWeights(1, 2, 3, 4);
        assertThat(w.forAxis(ChangeRiskCodes.AXIS_TEST_GAP)).isEqualTo(1);
        assertThat(w.forAxis(ChangeRiskCodes.AXIS_BLAST_RADIUS)).isEqualTo(2);
        assertThat(w.forAxis(ChangeRiskCodes.AXIS_DATA_RISK)).isEqualTo(3);
        assertThat(w.forAxis(ChangeRiskCodes.AXIS_UNCERTAINTY)).isEqualTo(4);
        assertThat(w.forAxis("unknownAxis")).isEqualTo(ChangeRiskWeights.DEFAULT_WEIGHT_BP);
        assertThat(w.asMap()).containsOnlyKeys(ChangeRiskCodes.AXIS_TEST_GAP,
                ChangeRiskCodes.AXIS_BLAST_RADIUS, ChangeRiskCodes.AXIS_DATA_RISK,
                ChangeRiskCodes.AXIS_UNCERTAINTY);
    }

    @Test
    void zeroWeightDeflatesAnAxisToZeroWeighted() {
        // a 0-weight blast axis contributes 0 to the max regardless of raw score.
        ScorerInputs in = new ScorerInputs(1, 0, 200, false, false, false,
                RiskFixtures.inferredCallers(200), List.of(), 0);
        RiskBlock block = scorer.score(in, new ChangeRiskWeights(10000, 0, 10000, 10000), List.of());
        // blast raw 100 → weighted 0; everything else 0 → overall 0 LOW.
        assertThat(block.overall().score()).isZero();
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
    }

    @Test
    void overWeightIsCappedAtHundredWeighted() {
        // a 50000 (5.0×) weight on a 50 raw axis → 250, capped at 100.
        ScorerInputs in = new ScorerInputs(0, 0, 8, false, false, false,
                RiskFixtures.inferredCallers(8), List.of(), 0); // blast 50
        RiskBlock block = scorer.score(in, new ChangeRiskWeights(10000, 50000, 10000, 10000), List.of());
        assertThat(block.overall().score()).isEqualTo(100);
        assertThat(block.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
    }
}
