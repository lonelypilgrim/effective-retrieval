package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CompletenessExpectation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T008/US1) — unit coverage for {@link PacketCompletenessScorer} over hand-built
 * {@link FixContextPacket} records (FR-006). Fixed 3-facet denominator {Tier-1 call-evidence test,
 * caller tier membership, negative-constraint posture}; {@code tables} recorded N/A. ≥5 distinct cases:
 * happy, empty, partial/malformed, boundary (clean posture still counts), negative-control wrong id.
 */
class PacketCompletenessScorerTest {

    private static final String TIER1_TEST = "test.junit.method:com.example.scorecard.FooServiceTest#shouldLoadFoo";
    private static final String SUBJECT = "java.method:com.example.scorecard.FooService#loadFoo()";
    private static final CompletenessExpectation EXPECTATION =
            new CompletenessExpectation(TIER1_TEST, "callers", 3);

    private final PacketCompletenessScorer scorer = new PacketCompletenessScorer();

    /** (1) happy — all three facets present → score 1.0, passed, evidence cites each, empty missing. */
    @Test
    void allThreeFacetsPresentScoresOneAndPasses() {
        FixContextPacket packet = packet(
                List.of(callEvidence(TIER1_TEST, SUBJECT)),
                List.of("subject", "callers", "callEvidenceTests", "negativeConstraints"),
                NegativeConstraintsBlock.clean(List.of()));

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        assertThat(score.missing()).isEmpty();
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains(TIER1_TEST))
                .anySatisfy(e -> assertThat(e).contains("callers"))
                .anySatisfy(e -> assertThat(e).contains("negativeConstraints"))
                .anySatisfy(e -> assertThat(e).contains("tables=N/A"));
    }

    /** (2) empty read model — empty testView/tierMembership, null constraints → defined low score, no throw. */
    @Test
    void emptyReadModelReturnsDefinedLowScoreNeverThrows() {
        FixContextPacket packet = packet(List.of(), List.of(), null);

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(0.0);
        assertThat(score.missing()).hasSize(3);
    }

    /** (3) partial — Tier-1 present but tierMembership empty → score 2/3, missing names the absent facet. */
    @Test
    void missingCallerTierLowersFractionAndNamesIt() {
        FixContextPacket packet = packet(
                List.of(callEvidence(TIER1_TEST, SUBJECT)),
                List.of("subject", "callEvidenceTests", "negativeConstraints"), // no "callers"
                NegativeConstraintsBlock.clean(List.of()));

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(2.0 / 3.0);
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("callers"));
    }

    /** (4) boundary — a CLEAN constraint posture still counts the posture facet (presence, not constrainedness). */
    @Test
    void cleanConstraintPostureStillCountsThePostureFacet() {
        FixContextPacket packet = packet(
                List.of(callEvidence(TIER1_TEST, SUBJECT)),
                List.of("subject", "callers", "callEvidenceTests", "negativeConstraints"),
                NegativeConstraintsBlock.clean(List.of())); // clean == true

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        assertThat(score.evidence()).anySatisfy(e -> assertThat(e).contains("negativeConstraints"));
    }

    /** (5) negative control — a DELIBERATELY WRONG expected Tier-1 id → facet 1 a MISS, passed=false. */
    @Test
    void wrongExpectedTier1IdIsAMissNotATrivialPass() {
        CompletenessExpectation wrong = new CompletenessExpectation(
                "test.junit.method:com.example.scorecard.FooServiceTest#thisDoesNotExist", "callers", 3);
        FixContextPacket packet = packet(
                List.of(callEvidence(TIER1_TEST, SUBJECT)),
                List.of("subject", "callers", "callEvidenceTests", "negativeConstraints"),
                NegativeConstraintsBlock.clean(List.of()));

        AgentTaskScore score = scorer.score(packet, wrong);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(2.0 / 3.0);
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("thisDoesNotExist"));
    }

    // ---- hand-built packet helpers -------------------------------------------------------------

    private static RecommendedTest callEvidence(String testId, String subjectId) {
        return new RecommendedTest(testId, "FooServiceTest", "shouldLoadFoo", "FooServiceTest#shouldLoadFoo",
                Tier.CALL_EVIDENCE, "INFERRED", List.of(new CoversEntry(subjectId, Tier.CALL_EVIDENCE)),
                "src/test/java/Foo.java", null, null, null);
    }

    private static FixContextPacket packet(List<RecommendedTest> mandatory, List<String> tierMembership,
                                           NegativeConstraintsBlock constraints) {
        ChangePacketTestView view = new ChangePacketTestView(mandatory, List.of(), List.of(),
                mandatory.isEmpty(), "caveat", java.util.Map.of(), java.util.Map.of(), "a1", "g1", "ok");
        return new FixContextPacket(
                "ok", null, null, null, null, false, null, null, null, null, null, null, null,
                constraints, null, view, List.of(), List.of(), tierMembership, false, null, null);
    }
}
