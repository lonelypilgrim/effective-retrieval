package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 181 (SC-001, FR-002) — UNIT-LEVEL parity: the YAML-default rule path produces a {@link RiskBlock}
 * {@code .equals} the test-scope {@code ChangeRiskScorer} oracle for ≥1 synthetic input PER axis-branch
 * (testGap×3, blastRadius×5 buckets + the public-entrypoint {@code +25}, dataRisk×4 combinations, uncertainty×5
 * buckets + the 3 codes). The facts the engine evaluates are derived from the SAME inputs the scorer scores,
 * so the comparison is a real oracle, not a frozen literal.
 */
class DefaultRiskRulesParityTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();
    private final RiskRuleEngine engine = new RiskRuleEngine();

    private void assertParity(ScorerInputs inputs) {
        RiskBlock oracle = scorer.score(inputs, ChangeRiskWeights.DEFAULT, List.of());
        RiskBlock evaluated = engine.evaluate(factsOf(inputs), RiskRuleSet.defaults());
        assertThat(evaluated).isEqualTo(oracle);
    }

    // ===== feature 189 (FR-011): a COMPUTED crossed_boundary_count changes NOTHING under defaults =====

    @Test
    void crossModuleSubjectIsByteIdenticalToTheBoundaryBlindOracle() {
        // The 153 oracle has NO boundary signal; with blastRadius.boundary still enabled:false, an engine
        // evaluation whose facts carry a NONZERO crossed_boundary_count must equal the oracle exactly —
        // fact-computed-but-rule-off is invisible on default output.
        ScorerInputs inputs = new ScorerInputs(1, 0, 12, false, true, false,
                inferredCallers(12), List.of(inferred("callee#c0")), 0);
        RiskBlock oracle = scorer.score(inputs, ChangeRiskWeights.DEFAULT, List.of());
        RiskBlock withBoundary = engine.evaluate(factsOf(inputs, 2), RiskRuleSet.defaults());
        RiskBlock withoutBoundary = engine.evaluate(factsOf(inputs, 0), RiskRuleSet.defaults());
        assertThat(withBoundary).isEqualTo(oracle);
        assertThat(withBoundary).isEqualTo(withoutBoundary);
        for (SubScore sub : withBoundary.subScores()) {
            assertThat(sub.reasons()).doesNotContain(RiskRuleCodes.CROSSED_MODULE_BOUNDARY);
        }
    }

    // ===== testGap (3 states) =====

    @Test
    void testGapCovered() {
        assertParity(new ScorerInputs(3, 0, 0, false, false, false, List.of(), List.of(), 0));
    }

    @Test
    void testGapNamingOnly() {
        assertParity(new ScorerInputs(0, 2, 0, false, false, false, List.of(), List.of(), 0));
    }

    @Test
    void testGapNone() {
        assertParity(new ScorerInputs(0, 0, 0, false, false, false, List.of(), List.of(), 0));
    }

    // ===== blastRadius (5 buckets + public-entrypoint +25) =====

    @Test
    void blastBucket0() {
        assertParity(clean(1));
    }

    @Test
    void blastBucket25() {
        assertParity(clean(4));
    }

    @Test
    void blastBucket50ManyCallers() {
        assertParity(clean(12)); // inbound 8..24 → 50 + MANY_CALLERS
    }

    @Test
    void blastBucket75() {
        assertParity(clean(40));
    }

    @Test
    void blastBucket100() {
        assertParity(clean(90));
    }

    @Test
    void blastPublicEntrypointAddsTwentyFiveCapped() {
        // bucket 100 (inbound 90) + public-entrypoint → min(100, 100+25) = 100, MANY_CALLERS + PUBLIC_ENTRYPOINT.
        assertParity(new ScorerInputs(1, 0, 90, true, false, false,
                inferredCallers(90), List.of(), 0));
    }

    @Test
    void blastPublicEntrypointOnLowBucket() {
        // inbound 1 → bucket 0; +25 public-entrypoint → 25, only PUBLIC_ENTRYPOINT (no MANY_CALLERS).
        assertParity(new ScorerInputs(1, 0, 1, true, false, false,
                inferredCallers(1), List.of(), 0));
    }

    // ===== dataRisk (4 combinations) =====

    @Test
    void dataRiskNeither() {
        assertParity(clean(1));
    }

    @Test
    void dataRiskEntityOnly() {
        assertParity(new ScorerInputs(1, 0, 1, false, true, false, inferredCallers(1), List.of(), 0));
    }

    @Test
    void dataRiskDeprecatedOnly() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, true, inferredCallers(1), List.of(), 0));
    }

    @Test
    void dataRiskEntityAndDeprecatedYields75WithBothCodes() {
        ScorerInputs inputs = new ScorerInputs(1, 0, 1, false, true, true, inferredCallers(1), List.of(), 0);
        RiskBlock oracle = scorer.score(inputs, ChangeRiskWeights.DEFAULT, List.of());
        RiskBlock evaluated = engine.evaluate(factsOf(inputs), RiskRuleSet.defaults());
        assertThat(evaluated).isEqualTo(oracle);
        // Pin the byte-exact 153 expectation: 75 with EXACTLY [PERSISTED_ENTITY_MEMBER, DEPRECATED_DECLARATION].
        SubScore dataRisk = evaluated.subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_DATA_RISK)).findFirst().orElseThrow();
        assertThat(dataRisk.score()).isEqualTo(75);
        assertThat(dataRisk.reasons()).containsExactly(
                ChangeRiskCodes.PERSISTED_ENTITY_MEMBER, ChangeRiskCodes.DEPRECATED_DECLARATION);
        assertThat(dataRisk.missingEvidence()).isEmpty();
    }

    @Test
    void dataRiskCleanEmitsNoPersistenceLinkOnlyInNeitherCase() {
        SubScore dataRisk = engine.evaluate(factsOf(clean(1)), RiskRuleSet.defaults()).subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_DATA_RISK)).findFirst().orElseThrow();
        assertThat(dataRisk.missingEvidence()).containsExactly(ChangeRiskCodes.NO_PERSISTENCE_LINK);
    }

    // ===== uncertainty (5 buckets + 3 codes) =====

    @Test
    void uncertaintyBucket0() {
        assertParity(clean(1)); // all-INFERRED callee → u=0
    }

    @Test
    void uncertaintyBucket25Heuristic() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, false,
                inferredCallers(1), List.of(heuristicDcf("c0")), 0)); // u=1
    }

    @Test
    void uncertaintyBucket50() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, false,
                inferredCallers(1), List.of(heuristicDcf("c0"), heuristicDcf("c1"), heuristicDcf("c2")), 0));
    }

    @Test
    void uncertaintyBucket75() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, false,
                inferredCallers(1), heuristicCallees(12), 0));
    }

    @Test
    void uncertaintyBucket100() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, false,
                inferredCallers(1), heuristicCallees(30), 0));
    }

    @Test
    void uncertaintyInterfaceAmbiguityCode() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, false,
                inferredCallers(1), List.of(), 2)); // interfaceAmbiguity contributes to u + INTERFACE_AMBIGUITY
    }

    @Test
    void uncertaintyUnresolvedCandidatesCode() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, false,
                inferredCallers(1), List.of(multiCandidate("c0")), 0));
    }

    @Test
    void uncertaintyAllThreeCodes() {
        assertParity(new ScorerInputs(1, 0, 1, false, false, false,
                inferredCallers(1), List.of(heuristicDcf("c0"), multiCandidate("c1")), 1));
    }

    // ===== multi-axis combined subjects (the §probe-table shapes; FR-002 byte-exact aggregation) =====

    @Test
    void probeGetPatientServiceBlastHubCleanUncertainty() {
        // 222 callers → blast 100 + MANY_CALLERS; covered; not entity; u=0 → overall HIGH/blastRadius.
        assertParity(new ScorerInputs(1, 0, 222, false, false, false, inferredCallers(222), List.of(), 0));
    }

    @Test
    void probeObsSetPersonEntityWithHubBlast() {
        // 127 callers (blast 100) + persisted entity (dataRisk 50) → overall 100/blastRadius.
        assertParity(new ScorerInputs(1, 0, 127, false, true, false, inferredCallers(127), List.of(), 0));
    }

    @Test
    void probeAllergyGetCommentEntityAndDeprecatedNoTests() {
        // 2 callers (blast 25), no tests (testGap 50), entity+deprecated (dataRisk 75) → overall 75/dataRisk.
        assertParity(new ScorerInputs(0, 0, 2, false, true, true, inferredCallers(2), List.of(), 0));
    }

    @Test
    void probeDispatcherServletPublicEntrypointNoTests() {
        // 1 caller (blast 0) + public entrypoint (+25 → 25), no tests (testGap 50) → overall 50/testGap.
        assertParity(new ScorerInputs(0, 0, 1, true, false, false, inferredCallers(1), List.of(), 0));
    }

    @Test
    void probePatientGetActiveIdentifiersEntityMediumBlastHeuristic() {
        // 8 callers (blast 50 + MANY_CALLERS), entity (dataRisk 50), 1 heuristic dcf callee (uncertainty 25).
        assertParity(new ScorerInputs(1, 0, 8, false, true, false,
                inferredCallers(8), List.of(heuristicDcf("c0")), 0));
    }

    // ===== reserved boundary slot never appears (scenario 8, FR-014) =====

    @Test
    void reservedBoundarySlotNeverFiresWithDefaults() {
        RiskBlock block = engine.evaluate(factsOf(clean(90)), RiskRuleSet.defaults());
        for (SubScore sub : block.subScores()) {
            assertThat(sub.reasons()).doesNotContain(RiskRuleCodes.CROSSED_MODULE_BOUNDARY);
        }
        // the reserved default rule is enabled:false
        RiskRule boundary = DefaultRiskRules.RULES.stream()
                .filter(r -> r.id().equals("blastRadius.boundary")).findFirst().orElseThrow();
        assertThat(boundary.enabled()).isFalse();
    }

    // ===== fact derivation mirroring the scorer's u/unresolved logic =====

    private static RiskFacts factsOf(ScorerInputs in) {
        // ScorerInputs is the BOUNDARY-BLIND 153 oracle input — 0 is its only faithful boundary count.
        return factsOf(in, 0);
    }

    private static RiskFacts factsOf(ScorerInputs in, int crossedBoundaryCount) {
        Set<String> uncertainEdges = new HashSet<>();
        for (Neighbor n : in.callers()) {
            if ("HEURISTIC".equals(n.confidence())) {
                uncertainEdges.add(n.targetId());
            }
        }
        for (Neighbor n : in.callees()) {
            if ("HEURISTIC".equals(n.confidence())
                    || "declaring-class-fallback".equals(n.resolutionStrategy())) {
                uncertainEdges.add(n.targetId());
            }
        }
        int u = uncertainEdges.size() + in.interfaceAmbiguityCount();
        boolean unresolved = false;
        List<Neighbor> all = new ArrayList<>(in.callers());
        all.addAll(in.callees());
        for (Neighbor n : all) {
            if (n.candidateCount() != null && n.candidateCount() > 1 && !uncertainEdges.contains(n.targetId())) {
                unresolved = true;
                break;
            }
        }
        return new RiskFacts(in.callEvidenceCount(), in.namingOnlyCount(), in.inboundCallerCount(),
                in.publicEntrypoint(), in.persistedEntityMember(), in.deprecatedDeclaration(),
                u, unresolved, in.interfaceAmbiguityCount(), crossedBoundaryCount, Map.of());
    }

    private static ScorerInputs clean(int inbound) {
        return new ScorerInputs(1, 0, inbound, false, false, false,
                inferredCallers(inbound), List.of(inferred("callee#c0")), 0);
    }

    private static Neighbor inferred(String id) {
        return new Neighbor(id, "java.method", id, "INFERRED", "exact-member", 1, false);
    }

    private static Neighbor heuristicDcf(String id) {
        return new Neighbor(id, "java.method", id, "HEURISTIC", "declaring-class-fallback", 1, false);
    }

    private static Neighbor multiCandidate(String id) {
        return new Neighbor(id, "java.method", id, "INFERRED", "single-implementor-interface", 3, false);
    }

    private static List<Neighbor> inferredCallers(int n) {
        List<Neighbor> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(inferred("caller#m" + i));
        }
        return out;
    }

    private static List<Neighbor> heuristicCallees(int n) {
        List<Neighbor> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(heuristicDcf("callee#h" + i));
        }
        return out;
    }
}
