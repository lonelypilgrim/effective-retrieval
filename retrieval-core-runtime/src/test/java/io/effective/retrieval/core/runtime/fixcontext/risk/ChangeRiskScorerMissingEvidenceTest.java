package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T012) — missingEvidence honesty: {@code no-exact-call-edges} ALWAYS present;
 * {@code no-churn-data} ALWAYS present; {@code no-persistence-link} iff dataRisk == 0; the all-axes-zero
 * subject surfaces the full missingEvidence set across the block.
 */
class ChangeRiskScorerMissingEvidenceTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();

    private List<String> allMissing(ScorerInputs in) {
        return scorer.score(in, ChangeRiskWeights.DEFAULT, List.of()).subScores().stream()
                .flatMap(s -> s.missingEvidence().stream()).toList();
    }

    @Test
    void noExactCallEdgesAndNoChurnAlwaysPresent() {
        // a heavily-covered entity hub: still carries the corpus-fact missing-evidence codes.
        List<String> missing = allMissing(new ScorerInputs(5, 0, 200, false, true, false,
                RiskFixtures.inferredCallers(200), List.of(), 0));
        assertThat(missing).contains(ChangeRiskCodes.NO_EXACT_CALL_EDGES, ChangeRiskCodes.NO_CHURN_DATA);
    }

    @Test
    void noPersistenceLinkOnlyWhenDataRiskZero() {
        assertThat(allMissing(new ScorerInputs(1, 0, 0, false, false, false, List.of(), List.of(), 0)))
                .contains(ChangeRiskCodes.NO_PERSISTENCE_LINK);
        assertThat(allMissing(new ScorerInputs(1, 0, 0, false, true, false, List.of(), List.of(), 0)))
                .doesNotContain(ChangeRiskCodes.NO_PERSISTENCE_LINK);
    }

    @Test
    void allAxesZeroSurfacesFullMissingEvidenceSet() {
        List<String> missing = allMissing(new ScorerInputs(1, 0, 0, false, false, false,
                List.of(), List.of(), 0));
        assertThat(missing).contains(ChangeRiskCodes.NO_PERSISTENCE_LINK,
                ChangeRiskCodes.NO_CHURN_DATA, ChangeRiskCodes.NO_EXACT_CALL_EDGES);
    }
}
