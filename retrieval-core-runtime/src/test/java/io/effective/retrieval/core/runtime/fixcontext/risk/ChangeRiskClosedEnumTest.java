package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 153/181 (T012 / TQ item 14, SC-011, FR-006) — across a fixture sweep of EVERY combination, NO
 * reason-code outside the CLOSED 9, NO missingEvidence outside the CLOSED 3, and NO configWarnings code outside
 * the CLOSED 2 is EVER emitted by the DEFAULT-rule engine path; the four sub-score names stay the closed axis
 * set; bands stay {low,medium,high}. The 3 NEW 181 diagnostic codes appear ONLY on invalid-config paths.
 */
class ChangeRiskClosedEnumTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();
    private final RiskRuleEngine engine = new RiskRuleEngine();

    @Test
    void noStringOutsideTheClosedEnumsIsEverEmitted() {
        List<ScorerInputs> sweep = sweep();
        for (ScorerInputs in : sweep) {
            RiskBlock block = scorer.score(in, ChangeRiskWeights.DEFAULT, List.of());
            assertThat(block.dominantAxis()).isIn(ChangeRiskCodes.AXIS_ORDER);
            assertThat(block.overall().band()).isIn(
                    ChangeRiskCodes.BAND_LOW, ChangeRiskCodes.BAND_MEDIUM, ChangeRiskCodes.BAND_HIGH);
            for (SubScore s : block.subScores()) {
                assertThat(s.name()).isIn(ChangeRiskCodes.AXIS_ORDER);
                assertThat(s.band()).isIn(
                        ChangeRiskCodes.BAND_LOW, ChangeRiskCodes.BAND_MEDIUM, ChangeRiskCodes.BAND_HIGH);
                assertThat(s.score()).isBetween(0, 100);
                assertThat(ChangeRiskCodes.REASON_CODES).containsAll(s.reasons());
                assertThat(ChangeRiskCodes.MISSING_EVIDENCE_CODES).containsAll(s.missingEvidence());
            }
            assertThat(ChangeRiskCodes.CONFIG_WARNING_CODES).containsAll(block.configWarnings());
        }
    }

    @Test
    void defaultRuleEnginePathEmitsOnlyClosed153Codes() {
        // Feature 189: every input evaluated TWICE — boundary count 0 AND nonzero (the fact is now
        // computed; with blastRadius.boundary still enabled:false it must stay invisible).
        for (ScorerInputs in : sweep()) {
            for (int crossedBoundaryCount : new int[]{0, 3}) {
                RiskBlock block = engine.evaluate(factsOf(in, crossedBoundaryCount), RiskRuleSet.defaults());
                assertThat(block.dominantAxis()).isIn(ChangeRiskCodes.AXIS_ORDER);
                assertThat(block.overall().band()).isIn(
                        ChangeRiskCodes.BAND_LOW, ChangeRiskCodes.BAND_MEDIUM, ChangeRiskCodes.BAND_HIGH);
                for (SubScore s : block.subScores()) {
                    assertThat(s.name()).isIn(ChangeRiskCodes.AXIS_ORDER);
                    assertThat(s.score()).isBetween(0, 100);
                    assertThat(ChangeRiskCodes.REASON_CODES).containsAll(s.reasons());
                    assertThat(ChangeRiskCodes.MISSING_EVIDENCE_CODES).containsAll(s.missingEvidence());
                    // The 3 NEW diagnostic codes NEVER appear as a reason/missingEvidence on the default path.
                    assertThat(s.reasons()).doesNotContainAnyElementsOf(RiskRuleCodes.NEW_DIAGNOSTIC_CODES);
                    // The boundary code never escapes on the default path (the rule ships enabled:false).
                    assertThat(s.reasons()).doesNotContain(RiskRuleCodes.CROSSED_MODULE_BOUNDARY);
                }
                assertThat(block.configWarnings()).isEmpty(); // engine emits no config warnings itself
            }
        }
    }

    @Test
    void nonzeroBoundaryFactLeavesDefaultOutputIdentical() {
        // Feature 189 (FR-011): for every sweep input the default-rule RiskBlock with a nonzero
        // crossed_boundary_count equals the count-0 block exactly.
        for (ScorerInputs in : sweep()) {
            assertThat(engine.evaluate(factsOf(in, 5), RiskRuleSet.defaults()))
                    .isEqualTo(engine.evaluate(factsOf(in, 0), RiskRuleSet.defaults()));
        }
    }

    @Test
    void newDiagnosticCodesAppearOnlyOnInvalidConfigPaths(@TempDir Path root) throws Exception {
        // A valid/absent config never emits a NEW code; an invalid rule emits exactly the right NEW code.
        RiskRulesConfigLoader loader = new RiskRulesConfigLoader();
        List<String> absentWarnings = new ArrayList<>();
        loader.resolve(root, null, absentWarnings::add);
        assertThat(absentWarnings).isEmpty();

        Path file = root.resolve(".er").resolve("risk-rules.yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "rules:\n"
                + "  - id: bogus\n    axis: blastRadius\n"
                + "    conditions: [{ fact: notAFact, op: \">\", operand: 0 }]\n"
                + "    score: 50\n    reasonCode: project.bogus\n");
        List<String> warnings = new ArrayList<>();
        loader.resolve(root, null, warnings::add);
        assertThat(warnings).containsExactly(RiskRuleCodes.UNKNOWN_FACT);
        assertThat(RiskRuleCodes.NEW_DIAGNOSTIC_CODES).containsAll(warnings);
    }

    @Test
    void configWarningsOnlyHoldClosedCodes() {
        RiskBlock block = scorer.score(RiskFixtures.clean(3), ChangeRiskWeights.DEFAULT,
                List.of(ChangeRiskCodes.MALFORMED_SETTINGS, ChangeRiskCodes.UNKNOWN_KEY));
        assertThat(block.configWarnings())
                .containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS, ChangeRiskCodes.UNKNOWN_KEY);
        assertThat(ChangeRiskCodes.CONFIG_WARNING_CODES).containsAll(block.configWarnings());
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

    private static List<ScorerInputs> sweep() {
        List<ScorerInputs> out = new ArrayList<>();
        int[] callerCounts = {0, 1, 2, 8, 25, 75, 222};
        int[][] coverage = {{0, 0}, {0, 2}, {3, 0}};
        boolean[] bools = {false, true};
        List<List<Neighbor>> calleeSets = List.of(
                List.of(),
                List.of(RiskFixtures.heuristicDcf("java.method:h#1")),
                List.of(RiskFixtures.multiCandidate("java.method:m#1")),
                List.of(RiskFixtures.heuristicDcf("java.method:h#1"),
                        RiskFixtures.multiCandidate("java.method:m#2")));
        for (int callers : callerCounts) {
            for (int[] cov : coverage) {
                for (boolean entity : bools) {
                    for (boolean deprecated : bools) {
                        for (boolean entry : bools) {
                            for (List<Neighbor> callees : calleeSets) {
                                for (int iface : new int[]{0, 1, 3}) {
                                    out.add(new ScorerInputs(cov[0], cov[1], callers, entry, entity,
                                            deprecated, RiskFixtures.inferredCallers(callers), callees, iface));
                                }
                            }
                        }
                    }
                }
            }
        }
        return out;
    }
}
