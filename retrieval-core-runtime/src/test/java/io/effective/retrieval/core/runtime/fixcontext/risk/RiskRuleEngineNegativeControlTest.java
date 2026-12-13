package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 181 (SC-004, scenario 4) — negative control: a clean subject (covering tests, 0–1 callers, not an
 * entity, not deprecated, no heuristic/unresolved edges) yields {@code overall.band=low}, every sub-score's
 * {@code reasons[]} empty, and an honest {@code missingEvidence} list — ZERO false medium/high signals.
 */
class RiskRuleEngineNegativeControlTest {

    private final RiskRuleEngine engine = new RiskRuleEngine();

    @Test
    void cleanSubjectYieldsLowBandNoFalseSignals() {
        // covered (callEvidence 1), 1 caller (bucket 0), not entity/deprecated, u=0, no unresolved/interface.
        RiskFacts clean = new RiskFacts(1, 0, 1, false, false, false, 0, false, 0, 0, Map.of());
        RiskBlock block = engine.evaluate(clean, RiskRuleSet.defaults());

        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
        assertThat(block.overall().score()).isZero();
        for (SubScore sub : block.subScores()) {
            assertThat(sub.reasons()).as(sub.name() + " reasons must be empty").isEmpty();
        }
        // Honest missingEvidence: dataRisk no-persistence-link + uncertainty always-on no-exact-call/no-churn.
        SubScore dataRisk = sub(block, ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(dataRisk.missingEvidence()).containsExactly(ChangeRiskCodes.NO_PERSISTENCE_LINK);
        SubScore uncertainty = sub(block, ChangeRiskCodes.AXIS_UNCERTAINTY);
        assertThat(uncertainty.missingEvidence()).containsExactly(
                ChangeRiskCodes.NO_EXACT_CALL_EDGES, ChangeRiskCodes.NO_CHURN_DATA);
    }

    @Test
    void leafZeroCallersZeroCalleesIsCleanLow() {
        RiskFacts leaf = new RiskFacts(1, 0, 0, false, false, false, 0, false, 0, 0, Map.of());
        RiskBlock block = engine.evaluate(leaf, RiskRuleSet.defaults());
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
        assertThat(sub(block, ChangeRiskCodes.AXIS_BLAST_RADIUS).score()).isZero();
        assertThat(sub(block, ChangeRiskCodes.AXIS_UNCERTAINTY).score()).isZero();
    }

    @Test
    void neverSatisfiableThresholdRuleNeverFires() {
        // A high inbound threshold that the subject can't satisfy is not an error — the bucket simply lands at 0.
        RiskFacts low = new RiskFacts(1, 0, 1, false, false, false, 0, false, 0, 0, Map.of());
        RiskBlock block = engine.evaluate(low, RiskRuleSet.defaults());
        assertThat(sub(block, ChangeRiskCodes.AXIS_BLAST_RADIUS).reasons()).isEmpty();
    }

    private static SubScore sub(RiskBlock block, String axis) {
        return block.subScores().stream().filter(s -> s.name().equals(axis)).findFirst().orElseThrow();
    }
}
