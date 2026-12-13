package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T013 / TQ item 11) — 100% reason coverage on medium/high overall bands: every medium/high
 * overall output has ≥1 non-empty contributing {@code reasons[]}; a LOW sub-score MAY still carry a reason;
 * reasons are emitted in a deterministic per-axis order.
 */
class ChangeRiskScorerReasonCoverageTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();

    @Test
    void everyMediumOrHighOverallHasAContributingReason() {
        int[] callerCounts = {0, 1, 2, 8, 25, 75};
        int[][] coverage = {{0, 0}, {0, 2}, {3, 0}};
        boolean[] bools = {false, true};
        for (int callers : callerCounts) {
            for (int[] cov : coverage) {
                for (boolean entity : bools) {
                    for (boolean deprecated : bools) {
                        for (boolean entry : bools) {
                            List<Neighbor> callees = new ArrayList<>();
                            callees.add(RiskFixtures.heuristicDcf("java.method:h#1"));
                            ScorerInputs in = new ScorerInputs(cov[0], cov[1], callers, entry, entity,
                                    deprecated, RiskFixtures.inferredCallers(callers), callees, 0);
                            RiskBlock block = scorer.score(in, ChangeRiskWeights.DEFAULT, List.of());
                            if (!ChangeRiskCodes.BAND_LOW.equals(block.overall().band())) {
                                long totalReasons = block.subScores().stream()
                                        .mapToLong(s -> s.reasons().size()).sum();
                                assertThat(totalReasons)
                                        .as("medium/high overall must carry >=1 reason: " + in)
                                        .isGreaterThan(0);
                            }
                        }
                    }
                }
            }
        }
    }

    /** A LOW sub-score MAY carry a reason (uncertainty 25 + HEURISTIC_LINKS_ONLY is band LOW). */
    @Test
    void lowSubScoreMayCarryAReason() {
        SubScore s = scorer.score(new ScorerInputs(1, 0, 0, false, false, false,
                        List.of(), List.of(RiskFixtures.heuristicDcf("java.method:h#1")), 0),
                ChangeRiskWeights.DEFAULT, List.of()).subScores().stream()
                .filter(x -> x.name().equals(ChangeRiskCodes.AXIS_UNCERTAINTY)).findFirst().orElseThrow();
        assertThat(s.band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
        assertThat(s.reasons()).containsExactly(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
    }

    /** dataRisk reasons emit in a deterministic order (PERSISTED_ENTITY_MEMBER before DEPRECATED_DECLARATION). */
    @Test
    void reasonsAreEmittedInDeterministicOrder() {
        SubScore s = scorer.score(new ScorerInputs(1, 0, 0, false, true, true, List.of(), List.of(), 0),
                ChangeRiskWeights.DEFAULT, List.of()).subScores().stream()
                .filter(x -> x.name().equals(ChangeRiskCodes.AXIS_DATA_RISK)).findFirst().orElseThrow();
        assertThat(s.reasons()).containsExactly(
                ChangeRiskCodes.PERSISTED_ENTITY_MEMBER, ChangeRiskCodes.DEPRECATED_DECLARATION);
    }
}
