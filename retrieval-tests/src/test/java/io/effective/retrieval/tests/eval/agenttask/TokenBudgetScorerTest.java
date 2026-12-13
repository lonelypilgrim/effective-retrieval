package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.OmittedSection;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TokenBudgetExpectation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T010/US2) — unit coverage for {@link TokenBudgetScorer} over hand-built
 * {@link FixContextPacket} records (FR-007). The ceiling is DERIVED from the served packet
 * ({@code min(effectiveTokenBudget*4, 262144)}), never a test literal. ≥5 distinct cases incl. a
 * NEGATIVE CONTROL whose {@code serializedByteSize} EXCEEDS the ceiling → passed=false.
 */
class TokenBudgetScorerTest {

    private static final String SUBJECT = "java.method:com.example.scorecard.FooService#loadFoo()";
    private static final TokenBudgetExpectation EXPECTATION = new TokenBudgetExpectation(SUBJECT, 2000);

    private final TokenBudgetScorer scorer = new TokenBudgetScorer();

    /** (1) happy — bytes ≤ derived ceiling, subject present, not exceeded, omitted enumerated → passed. */
    @Test
    void compliantPacketWithOmittedSectionsPasses() {
        // budget 2000 tokens → ceiling = min(8000, 262144) = 8000.
        FixContextPacket packet = packet(2000, 5000, false,
                List.of(omitted("crossModule", 3), omitted("risk", 1)));

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains("serializedByteSize=5000"))
                .anySatisfy(e -> assertThat(e).contains("ceiling=8000"))
                .anySatisfy(e -> assertThat(e).contains("omitted=crossModule"))
                .anySatisfy(e -> assertThat(e).contains("omitted=risk"));
    }

    /** (2) boundary fit-all — omitted empty + within ceiling → passed (non-vacuous omission accounting). */
    @Test
    void fitAllWithEmptyOmittedPasses() {
        FixContextPacket packet = packet(2000, 4000, false, List.of());

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.evidence()).anySatisfy(e -> assertThat(e).contains("omitted=<none>"));
    }

    /** (3) empty read model — null subject/budget → defined score, never throws. */
    @Test
    void emptyReadModelReturnsDefinedScoreNeverThrows() {
        FixContextPacket packet = new FixContextPacket(
                "ok", null, null, null, null, false, null, null, null, null, null, null, null, null);

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).isNotEmpty();
    }

    /** (4) malformed — exceeded-by-mandatory true (silent truncation hazard) → passed=false. */
    @Test
    void budgetExceededByMandatoryFailsTheRow() {
        FixContextPacket packet = packet(2000, 5000, true, List.of(omitted("risk", 1)));

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("budgetExceededByMandatory"));
    }

    /** (5) NEGATIVE CONTROL — serializedByteSize EXCEEDS the derived ceiling → passed=false with the
     *  byte-ceiling violation in missing (proves the scorer fails on a non-compliant packet). */
    @Test
    void serializedSizeOverCeilingFailsTheRow() {
        // budget 2000 → ceiling 8000; serialized 9000 > 8000.
        FixContextPacket packet = packet(2000, 9000, false, List.of());

        AgentTaskScore score = scorer.score(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m ->
                assertThat(m).contains("serializedByteSize=9000").contains("ceiling=8000"));
    }

    /** Ceiling is CAPPED at 262144 even for a huge token budget (mirrors RESPONSE_SIZE_CEILING). */
    @Test
    void ceilingIsCappedAtResponseSizeCeiling() {
        // budget 1_000_000 tokens → *4 = 4_000_000 but capped to 262144; serialized 262145 > 262144 → fail.
        FixContextPacket packet = packet(1_000_000, 262_145, false, List.of());

        AgentTaskScore score = scorer.score(packet, new TokenBudgetExpectation(SUBJECT, 1_000_000));

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("ceiling=262144"));
    }

    // ---- hand-built packet helpers -------------------------------------------------------------

    private static OmittedSection omitted(String section, int count) {
        return new OmittedSection(section, count, "assemble_fix_context", java.util.Map.of());
    }

    private static FixContextPacket packet(int effectiveTokenBudget, int serializedByteSize,
                                           boolean budgetExceededByMandatory, List<OmittedSection> omitted) {
        FixContextPacket.Subject subject = new FixContextPacket.Subject(SUBJECT, "loadFoo",
                "com.example.scorecard.FooService.loadFoo", "java.method",
                "java.class:com.example.scorecard.FooService", "Foo.java", 1, 2, "EXACT");
        return new FixContextPacket(
                "ok", subject, null, null, null, false, null, null, null, null, null, null, null,
                null, null, null, omitted, List.of(), List.of("subject", "callers"),
                budgetExceededByMandatory, effectiveTokenBudget, serializedByteSize);
    }
}
