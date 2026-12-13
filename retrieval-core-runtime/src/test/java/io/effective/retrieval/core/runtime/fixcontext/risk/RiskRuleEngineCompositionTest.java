package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Bucket;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Condition;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Op;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Score;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.ScoreDelta;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Step;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 181 (FR-003/FR-008) — the engine-owned composition algebra in isolation: bucket "highest matching
 * threshold wins", per-axis {@code max(score) + Σ scoreDelta} capped at 100, max-of-weighted-axes overall,
 * {@code dominantAxis} tie order, configurable band cutoffs, and project-axis ordering.
 */
class RiskRuleEngineCompositionTest {

    private final RiskRuleEngine engine = new RiskRuleEngine();

    private static RiskFacts facts(int inbound, int u) {
        return new RiskFacts(1, 0, inbound, false, false, false, u, false, 0, 0, Map.of());
    }

    private static RiskRuleSet setOf(List<RiskRule> rules) {
        return new RiskRuleSet(rules, ChangeRiskWeights.DEFAULT, RiskRuleSet.DEFAULT_BAND_CUTOFFS);
    }

    private static SubScore axis(RiskBlock block, String name) {
        return block.subScores().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void bucketHighestMatchingThresholdWins() {
        RiskRule bucket = new RiskRule("b", ChangeRiskCodes.AXIS_BLAST_RADIUS, List.of(),
                new Bucket(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, List.of(
                        new Step(0, 0), new Step(2, 25), new Step(8, 50))),
                null, List.of(), true);
        assertThat(axis(engine.evaluate(facts(1, 0), setOf(List.of(bucket))), ChangeRiskCodes.AXIS_BLAST_RADIUS)
                .score()).isZero();
        assertThat(axis(engine.evaluate(facts(5, 0), setOf(List.of(bucket))), ChangeRiskCodes.AXIS_BLAST_RADIUS)
                .score()).isEqualTo(25);
        assertThat(axis(engine.evaluate(facts(100, 0), setOf(List.of(bucket))), ChangeRiskCodes.AXIS_BLAST_RADIUS)
                .score()).isEqualTo(50);
    }

    @Test
    void scoreDeltaIsAdditiveAndCappedAtHundred() {
        RiskRule base = new RiskRule("base", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                List.of(new Condition(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, null, Op.GE, 1)),
                new Score(90), "PUBLIC_ENTRYPOINT", List.of(), true);
        RiskRule delta = new RiskRule("delta", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                List.of(new Condition(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, null, Op.GE, 1)),
                new ScoreDelta(25), "MANY_CALLERS", List.of(), true);
        // max(90) + 25 = 115 → capped at 100.
        assertThat(axis(engine.evaluate(facts(1, 0), setOf(List.of(base, delta))),
                ChangeRiskCodes.AXIS_BLAST_RADIUS).score()).isEqualTo(100);
    }

    @Test
    void axisScoreIsMaxOfFiredScoresNotSum() {
        RiskRule r50 = new RiskRule("r50", ChangeRiskCodes.AXIS_DATA_RISK,
                List.of(new Condition(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, null, Op.GE, 1)),
                new Score(50), "PERSISTED_ENTITY_MEMBER", List.of(), true);
        RiskRule r75 = new RiskRule("r75", ChangeRiskCodes.AXIS_DATA_RISK,
                List.of(new Condition(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, null, Op.GE, 1)),
                new Score(75), "DEPRECATED_DECLARATION", List.of(), true);
        assertThat(axis(engine.evaluate(facts(1, 0), setOf(List.of(r50, r75))),
                ChangeRiskCodes.AXIS_DATA_RISK).score()).isEqualTo(75);
    }

    @Test
    void disabledRuleNeverFires() {
        RiskRule off = new RiskRule("off", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                List.of(new Condition(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, null, Op.GE, 1)),
                new Score(100), "MANY_CALLERS", List.of(), false);
        SubScore blast = axis(engine.evaluate(facts(50, 0), setOf(List.of(off))),
                ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(blast.score()).isZero();
        assertThat(blast.reasons()).isEmpty();
    }

    @Test
    void overallIsMaxOfWeightedAxesAndDominantAxisFollowsTieOrder() {
        // Two axes tie at 50; testGap sorts before blastRadius in the tie order → dominant = testGap.
        RiskRule tg = new RiskRule("tg", ChangeRiskCodes.AXIS_TEST_GAP, List.of(),
                new Score(50), "NO_COVERING_TESTS", List.of(), true);
        RiskRule br = new RiskRule("br", ChangeRiskCodes.AXIS_BLAST_RADIUS, List.of(),
                new Score(50), "MANY_CALLERS", List.of(), true);
        RiskBlock block = engine.evaluate(facts(1, 0), setOf(List.of(br, tg)));
        assertThat(block.overall().score()).isEqualTo(50);
        assertThat(block.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_TEST_GAP);
    }

    @Test
    void weightDownscalesAnAxisInTheWeightedMax() {
        RiskRule br = new RiskRule("br", ChangeRiskCodes.AXIS_BLAST_RADIUS, List.of(),
                new Score(100), "MANY_CALLERS", List.of(), true);
        ChangeRiskWeights w = new ChangeRiskWeights(10000, 3000, 10000, 10000);
        RiskRuleSet set = new RiskRuleSet(List.of(br), w, RiskRuleSet.DEFAULT_BAND_CUTOFFS);
        RiskBlock block = engine.evaluate(facts(1, 0), set);
        // raw axis 100, weighted = min(100, 100 × 3000 / 10000) = 30 → LOW overall.
        assertThat(block.overall().score()).isEqualTo(30);
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
    }

    @Test
    void configurableBandCutoffsChangeTheBand() {
        RiskRule tg = new RiskRule("tg", ChangeRiskCodes.AXIS_TEST_GAP, List.of(),
                new Score(50), "NO_COVERING_TESTS", List.of(), true);
        // Default cutoffs [34,67] → 50 is MEDIUM. Tighten high floor to 45 → 50 becomes HIGH.
        RiskRuleSet tightened = new RiskRuleSet(List.of(tg), ChangeRiskWeights.DEFAULT, List.of(20, 45));
        assertThat(engine.evaluate(facts(1, 0), tightened).overall().band())
                .isEqualTo(ChangeRiskCodes.BAND_HIGH);
    }

    @Test
    void projectAxisSortsAfterTheFourCanonicalAxes() {
        RiskRule project = new RiskRule("p", "securityRisk", List.of(),
                new Score(40), "project.security", List.of(), true);
        RiskBlock block = engine.evaluate(facts(1, 0), setOf(List.of(project)));
        List<String> axisNames = block.subScores().stream().map(SubScore::name).toList();
        assertThat(axisNames).containsExactly(
                ChangeRiskCodes.AXIS_TEST_GAP, ChangeRiskCodes.AXIS_BLAST_RADIUS,
                ChangeRiskCodes.AXIS_DATA_RISK, ChangeRiskCodes.AXIS_UNCERTAINTY, "securityRisk");
        assertThat(axis(block, "securityRisk").reasons()).containsExactly("project.security");
    }
}
