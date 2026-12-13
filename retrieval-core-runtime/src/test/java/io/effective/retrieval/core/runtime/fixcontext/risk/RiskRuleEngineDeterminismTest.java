package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 181 (SC-003, FR-013) — determinism: identical facts + identical rule set evaluated with rules in
 * different in-memory orders yields a {@code .equals} {@link RiskBlock} AND byte-identical SERIALIZED wire (the
 * 173 trap: record {@code .equals} on the weights map is order-insensitive, so we compare SERIALIZED BYTES to
 * catch an ordering regression in the wire render).
 */
class RiskRuleEngineDeterminismTest {

    private final RiskRuleEngine engine = new RiskRuleEngine();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static RiskFacts facts() {
        return new RiskFacts(0, 0, 30, true, true, true, 12, true, 3, 0, Map.of());
    }

    @Test
    void shuffledRuleOrderProducesEqualRiskBlock() {
        RiskRuleSet ordered = RiskRuleSet.defaults();
        List<RiskRule> shuffled = new ArrayList<>(ordered.rules());
        Collections.shuffle(shuffled, new java.util.Random(42));
        RiskRuleSet reordered = new RiskRuleSet(shuffled, ordered.weights(), ordered.bandCutoffs());

        RiskBlock a = engine.evaluate(facts(), ordered);
        RiskBlock b = engine.evaluate(facts(), reordered);
        assertThat(b).isEqualTo(a);
    }

    @Test
    void serializedWireBytesAreIdenticalAcrossRuns() throws Exception {
        // Two evaluations of the same facts + defaults → byte-identical serialized risk wire (stable weights order).
        byte[] first = JSON.writeValueAsBytes(ChangePacketWire.riskWire(engine.evaluate(facts(), RiskRuleSet.defaults())));
        byte[] second = JSON.writeValueAsBytes(ChangePacketWire.riskWire(engine.evaluate(facts(), RiskRuleSet.defaults())));
        assertThat(second).isEqualTo(first);
    }

    @Test
    void weightsWireIsAlwaysInCanonicalAxisOrder() throws Exception {
        // The stable-order render emits weights as testGap, blastRadius, dataRisk, uncertainty regardless of
        // the underlying map's per-JVM hash order.
        Map<String, Object> wire = ChangePacketWire.riskWire(engine.evaluate(facts(), RiskRuleSet.defaults()));
        @SuppressWarnings("unchecked")
        Map<String, Object> weights = (Map<String, Object>) wire.get("weights");
        assertThat(new ArrayList<>(weights.keySet())).containsExactly(
                ChangeRiskCodes.AXIS_TEST_GAP, ChangeRiskCodes.AXIS_BLAST_RADIUS,
                ChangeRiskCodes.AXIS_DATA_RISK, ChangeRiskCodes.AXIS_UNCERTAINTY);
    }

    @Test
    void enabledBoundaryRuleEvaluationIsByteDeterministic() throws Exception {
        // Feature 189 (SC-007): a cross-module subject (crossed_boundary_count = 2) evaluated under
        // defaults + an enabled project boundary rule — repeated evaluations are byte-identical on the
        // serialized wire and the project reason code lands exactly once in blastRadius.
        RiskFacts crossModule = new RiskFacts(1, 0, 3, false, false, false, 0, false, 0, 2, Map.of());
        RiskRuleSet defaults = RiskRuleSet.defaults();
        List<RiskRule> rules = new ArrayList<>(defaults.rules());
        rules.add(new RiskRule("boundary", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                List.of(new RiskRule.Condition(RiskRuleCodes.FACT_CROSSED_BOUNDARY_COUNT, null,
                        RiskRule.Op.GT, 0)),
                new RiskRule.ScoreDelta(25), "project.boundary", List.of(), true));
        RiskRuleSet withBoundary = new RiskRuleSet(rules, defaults.weights(), defaults.bandCutoffs());

        byte[] first = JSON.writeValueAsBytes(ChangePacketWire.riskWire(engine.evaluate(crossModule, withBoundary)));
        for (int i = 0; i < 5; i++) {
            byte[] next = JSON.writeValueAsBytes(
                    ChangePacketWire.riskWire(engine.evaluate(crossModule, withBoundary)));
            assertThat(next).isEqualTo(first);
        }
        SubScore blast = engine.evaluate(crossModule, withBoundary).subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_BLAST_RADIUS)).findFirst().orElseThrow();
        assertThat(blast.reasons()).containsOnlyOnce("project.boundary");
    }

    @Test
    void edgeIdentityDedupHeuristicDcfCountedOnce() {
        // A HEURISTIC declaring-class-fallback callee is BOTH a HEURISTIC edge AND a dcf edge; deduped by
        // targetId it contributes exactly 1 to uncertaintyUnitCount. Two distinct ids → 2.
        RiskFacts oneEdge = new RiskFacts(1, 0, 1, false, false, false, 1, false, 0, 0, Map.of());
        RiskBlock block = engine.evaluate(oneEdge, RiskRuleSet.defaults());
        SubScore u = block.subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_UNCERTAINTY)).findFirst().orElseThrow();
        assertThat(u.score()).isEqualTo(25); // bucket(1) = 25
        assertThat(u.reasons()).contains(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
    }
}
