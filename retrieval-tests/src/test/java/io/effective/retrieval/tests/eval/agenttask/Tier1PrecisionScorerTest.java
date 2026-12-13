package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.Tier1PrecisionExpectation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T012/US3) — unit coverage for {@link Tier1PrecisionScorer} over hand-built
 * {@link RecommendTestsResult} records (FR-008). Tier-1 is PER-TEST {@code tier()==CALL_EVIDENCE} (NOT
 * mere {@code directEvidenceTests} membership). P@k = call-evidence-with-genuine-covers ÷ all-Tier-1.
 * ≥5 distinct cases incl. the class-naming negative control that MUST NOT count as Tier-1.
 */
class Tier1PrecisionScorerTest {

    private static final String SUBJECT = "java.method:com.example.scorecard.FooService#loadFoo()";
    private static final String FOO_TEST = "test.junit.method:com.example.scorecard.FooServiceTest#shouldLoadFoo";
    private static final String WIDGET_TEST = "test.junit.method:com.example.scorecard.WidgetServiceTest#shouldRenderWidget";
    private static final Tier1PrecisionExpectation EXPECTATION =
            new Tier1PrecisionExpectation(SUBJECT, FOO_TEST, WIDGET_TEST, 1.0);

    private final Tier1PrecisionScorer scorer = new Tier1PrecisionScorer();

    /** (1) happy — one call-evidence test with a genuine covers entry → P@k 1.0, passed, cites tier/confidence. */
    @Test
    void singleCallEvidenceWithCoversScoresOne() {
        RecommendTestsResult result = result(List.of(
                test(FOO_TEST, Tier.CALL_EVIDENCE, "INFERRED", List.of(new CoversEntry(SUBJECT, Tier.CALL_EVIDENCE)))));

        AgentTaskScore score = scorer.score(result, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        assertThat(score.evidence()).anySatisfy(e ->
                assertThat(e).contains(FOO_TEST).contains("call-evidence").contains("INFERRED"));
    }

    /** (2) empty read model — no tests → defined zero/honest result, never throws. */
    @Test
    void emptyResultReturnsDefinedScoreNeverThrows() {
        AgentTaskScore score = scorer.score(result(List.of()), EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).isNotEmpty();
    }

    /** (3) malformed — a call-evidence test with NO covers entry for the subject → P@k <1.0, passed=false. */
    @Test
    void callEvidenceWithoutCoversForSubjectLowersPrecision() {
        RecommendTestsResult result = result(List.of(
                test(FOO_TEST, Tier.CALL_EVIDENCE, "INFERRED",
                        List.of(new CoversEntry("java.method:other#x()", Tier.CALL_EVIDENCE)))));

        AgentTaskScore score = scorer.score(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(0.0); // 0 genuine / 1 Tier-1
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains(FOO_TEST));
    }

    /** (4) boundary — only a class-naming test → Tier-1 denominator 0 → defined zero, no divide-by-zero. */
    @Test
    void onlyClassNamingTestYieldsZeroDenominatorWithoutThrow() {
        RecommendTestsResult result = result(List.of(
                test(WIDGET_TEST, Tier.CLASS_NAMING, "HEURISTIC", List.of())));

        AgentTaskScore score = scorer.score(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(0.0);
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("no Tier-1"));
    }

    /** (5) NEGATIVE CONTROL — a class-naming WidgetServiceTest mixed in MUST NOT be counted as Tier-1. */
    @Test
    void classNamingTestIsNotCountedAsTier1() {
        RecommendTestsResult result = result(List.of(
                test(FOO_TEST, Tier.CALL_EVIDENCE, "INFERRED", List.of(new CoversEntry(SUBJECT, Tier.CALL_EVIDENCE))),
                test(WIDGET_TEST, Tier.CLASS_NAMING, "HEURISTIC", List.of())));

        AgentTaskScore score = scorer.score(result, EXPECTATION);

        // Denominator stays 1 (only FOO is Tier-1) → P@k 1.0; the naming test never inflates the denominator.
        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        assertThat(score.evidence()).noneSatisfy(e -> assertThat(e).contains(WIDGET_TEST));
    }

    // ---- hand-built result helpers -------------------------------------------------------------

    private static RecommendedTest test(String testId, Tier tier, String confidence, List<CoversEntry> covers) {
        return new RecommendedTest(testId, "C", "m", "C#m", tier, confidence, covers, "src/T.java", null, null, null);
    }

    private static RecommendTestsResult result(List<RecommendedTest> directEvidence) {
        return new RecommendTestsResult("ok", null, List.of(SUBJECT), directEvidence, List.of(), List.of(),
                java.util.Map.of(), directEvidence.size(), java.util.Map.of(), false, 0, false, 0, null,
                RecommendTestsResult.CAVEAT, "a1", "g1");
    }
}
