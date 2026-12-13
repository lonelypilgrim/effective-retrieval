package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 153 (T008 / TQ items 2/13) — EVERY FR-005a curve cell + bucket boundary of the pure
 * {@link ChangeRiskScorer}: testGap 0/25/50; blast STRUCTURAL buckets 0-1→0 / 2-7→25 / 8-24→50 / 25-74→75 /
 * ≥75→100 with the gate-3 C2 crossings (1→2, 7→8, 24→25, 74→75); MANY_CALLERS at bucket≥50; PUBLIC_ENTRYPOINT
 * +25 capped at 100; uncertainty u-buckets 0/1-2→25/3-9→50/10-24→75/≥25→100. Integer-only, no float.
 */
class ChangeRiskScorerTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();

    private SubScore axis(ScorerInputs in, String axisName) {
        return scorer.score(in, ChangeRiskWeights.DEFAULT, List.of()).subScores().stream()
                .filter(s -> s.name().equals(axisName)).findFirst().orElseThrow();
    }

    private Map<String, SubScore> byAxis(ScorerInputs in) {
        return scorer.score(in, ChangeRiskWeights.DEFAULT, List.of()).subScores().stream()
                .collect(Collectors.toMap(SubScore::name, s -> s));
    }

    // ===== testGap curve: 0 (covered) / 25 (naming-only) / 50 (uncovered) =====

    @Test
    void testGapCovered() {
        SubScore s = axis(new ScorerInputs(3, 0, 0, false, false, false, List.of(), List.of(), 0),
                ChangeRiskCodes.AXIS_TEST_GAP);
        assertThat(s.score()).isZero();
        assertThat(s.band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
        assertThat(s.reasons()).isEmpty();
    }

    @Test
    void testGapNamingOnly() {
        SubScore s = axis(new ScorerInputs(0, 2, 0, false, false, false, List.of(), List.of(), 0),
                ChangeRiskCodes.AXIS_TEST_GAP);
        assertThat(s.score()).isEqualTo(25);
        assertThat(s.band()).isEqualTo(ChangeRiskCodes.BAND_LOW);
        assertThat(s.reasons()).containsExactly(ChangeRiskCodes.NAMING_ONLY_COVERAGE);
    }

    @Test
    void testGapUncovered() {
        SubScore s = axis(new ScorerInputs(0, 0, 0, false, false, false, List.of(), List.of(), 0),
                ChangeRiskCodes.AXIS_TEST_GAP);
        assertThat(s.score()).isEqualTo(50);
        assertThat(s.band()).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(s.reasons()).containsExactly(ChangeRiskCodes.NO_COVERING_TESTS);
    }

    // ===== blast bucket curve + crossings (gate-3 C2: count==1 → 0) =====

    @ParameterizedTest
    @CsvSource({
            "0,0", "1,0",      // 0-1 → 0 (the gate-3 C2 fix: a single caller is bucket 0)
            "2,25", "7,25",    // 2-7 → 25
            "8,50", "24,50",   // 8-24 → 50
            "25,75", "74,75",  // 25-74 → 75
            "75,100", "433,100" // ≥75 → 100 (corpus max 433)
    })
    void blastBucketCurve(int inbound, int expectedScore) {
        SubScore s = axis(RiskFixtures.clean(inbound), ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(s.score()).isEqualTo(expectedScore);
    }

    @Test
    void blastManyCallersFiresAtBucket50AndAbove() {
        assertThat(axis(RiskFixtures.clean(7), ChangeRiskCodes.AXIS_BLAST_RADIUS).reasons())
                .doesNotContain(ChangeRiskCodes.MANY_CALLERS);
        assertThat(axis(RiskFixtures.clean(8), ChangeRiskCodes.AXIS_BLAST_RADIUS).reasons())
                .contains(ChangeRiskCodes.MANY_CALLERS);
        assertThat(axis(RiskFixtures.clean(75), ChangeRiskCodes.AXIS_BLAST_RADIUS).reasons())
                .contains(ChangeRiskCodes.MANY_CALLERS);
    }

    @Test
    void publicEntrypointAddsTwentyFiveCappedAt100() {
        // 1 caller (bucket 0) + entrypoint = 25 (the DispatcherServlet#init probe shape).
        SubScore lowBlast = axis(new ScorerInputs(1, 0, 1, true, false, false,
                RiskFixtures.inferredCallers(1), List.of(), 0), ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(lowBlast.score()).isEqualTo(25);
        assertThat(lowBlast.reasons()).containsExactly(ChangeRiskCodes.PUBLIC_ENTRYPOINT);

        // 100 (≥75) + 25 entrypoint capped at 100.
        SubScore hub = axis(new ScorerInputs(1, 0, 200, true, false, false,
                RiskFixtures.inferredCallers(200), List.of(), 0), ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(hub.score()).isEqualTo(100);
        assertThat(hub.reasons()).contains(ChangeRiskCodes.MANY_CALLERS, ChangeRiskCodes.PUBLIC_ENTRYPOINT);
    }

    // ===== dataRisk curve: 50 / 50 / 75-combined / 0 =====

    @Test
    void dataRiskEntityOnly() {
        SubScore s = byAxis(new ScorerInputs(1, 0, 0, false, true, false, List.of(), List.of(), 0))
                .get(ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(s.score()).isEqualTo(50);
        assertThat(s.reasons()).containsExactly(ChangeRiskCodes.PERSISTED_ENTITY_MEMBER);
        assertThat(s.missingEvidence()).doesNotContain(ChangeRiskCodes.NO_PERSISTENCE_LINK);
    }

    @Test
    void dataRiskDeprecatedOnly() {
        SubScore s = byAxis(new ScorerInputs(1, 0, 0, false, false, true, List.of(), List.of(), 0))
                .get(ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(s.score()).isEqualTo(50);
        assertThat(s.reasons()).containsExactly(ChangeRiskCodes.DEPRECATED_DECLARATION);
    }

    @Test
    void dataRiskBothFireCombinedSeventyFive() {
        SubScore s = byAxis(new ScorerInputs(1, 0, 0, false, true, true, List.of(), List.of(), 0))
                .get(ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(s.score()).isEqualTo(75);
        assertThat(s.reasons()).containsExactly(
                ChangeRiskCodes.PERSISTED_ENTITY_MEMBER, ChangeRiskCodes.DEPRECATED_DECLARATION);
        assertThat(s.band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
    }

    @Test
    void dataRiskNeitherIsZeroWithNoPersistenceLink() {
        SubScore s = byAxis(new ScorerInputs(1, 0, 0, false, false, false, List.of(), List.of(), 0))
                .get(ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(s.score()).isZero();
        assertThat(s.reasons()).isEmpty();
        assertThat(s.missingEvidence()).containsExactly(ChangeRiskCodes.NO_PERSISTENCE_LINK);
    }

    // ===== uncertainty u-bucket curve =====

    @ParameterizedTest
    @CsvSource({"0,0", "1,25", "2,25", "3,50", "9,50", "10,75", "24,75", "25,100", "40,100"})
    void uncertaintyBucketCurve(int u, int expectedScore) {
        // build u distinct HEURISTIC callee edges.
        List<Neighbor> callees = new java.util.ArrayList<>();
        for (int i = 0; i < u; i++) {
            callees.add(RiskFixtures.heuristicDcf("java.method:callee#h" + i));
        }
        SubScore s = axis(new ScorerInputs(1, 0, 0, false, false, false, List.of(), callees, 0),
                ChangeRiskCodes.AXIS_UNCERTAINTY);
        assertThat(s.score()).isEqualTo(expectedScore);
        if (u > 0) {
            assertThat(s.reasons()).contains(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
        } else {
            assertThat(s.reasons()).isEmpty();
        }
    }

    @Test
    void zeroExactCallsDoesNotInflateUncertaintyForCleanChain() {
        // all-INFERRED single-candidate neighborhood → uncertainty 0 despite 0 EXACT calls.
        SubScore s = axis(RiskFixtures.clean(5), ChangeRiskCodes.AXIS_UNCERTAINTY);
        assertThat(s.score()).isZero();
        assertThat(s.reasons()).isEmpty();
        assertThat(s.missingEvidence()).contains(ChangeRiskCodes.NO_EXACT_CALL_EDGES);
    }

    @Test
    void interfaceAmbiguityCountFeedsUncertainty() {
        SubScore s = axis(new ScorerInputs(1, 0, 0, false, false, false, List.of(), List.of(), 2),
                ChangeRiskCodes.AXIS_UNCERTAINTY);
        assertThat(s.score()).isEqualTo(25); // u = 0 edges + 2 interface = 2 → bucket 25
        assertThat(s.reasons()).contains(ChangeRiskCodes.INTERFACE_AMBIGUITY,
                ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
    }

    @Test
    void subScoresAreTheFourAxesInFixedOrder() {
        List<SubScore> subs = scorer.score(RiskFixtures.clean(0), ChangeRiskWeights.DEFAULT, List.of())
                .subScores();
        assertThat(subs).extracting(SubScore::name).containsExactly(
                ChangeRiskCodes.AXIS_TEST_GAP, ChangeRiskCodes.AXIS_BLAST_RADIUS,
                ChangeRiskCodes.AXIS_DATA_RISK, ChangeRiskCodes.AXIS_UNCERTAINTY);
    }
}
