package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CoverageGapExpectation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T018/US4) — unit coverage for {@link CoverageGapScorer} over hand-built
 * {@link RecommendTestsResult} records (FR-009). The scorer has TWO modes: {@code scoreUncovered}
 * (expects a {@code no-test-link} gap at the exact id) and {@code scoreCovered} (expects NO gap). ≥5
 * distinct cases incl. the covered-subject honest-no-gap negative control.
 */
class CoverageGapScorerTest {

    private static final String UNUSED = "java.method:com.example.scorecard.FooService#unusedThing()";
    private static final String LOADFOO = "java.method:com.example.scorecard.FooService#loadFoo()";
    private static final CoverageGapExpectation EXPECTATION = new CoverageGapExpectation(UNUSED, LOADFOO);

    private final CoverageGapScorer scorer = new CoverageGapScorer();

    /** (1) happy — coverageGaps contains the exact unused id with reason no-test-link → passed, cites id+reason. */
    @Test
    void exactGapWithNoTestLinkReasonPasses() {
        RecommendTestsResult result = result(List.of(CoverageGap.noTestLink(UNUSED)));

        AgentTaskScore score = scorer.scoreUncovered(result, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.evidence()).anySatisfy(e ->
                assertThat(e).contains(UNUSED).contains("no-test-link"));
    }

    /** (2) empty read model — no gaps for the uncovered expectation → passed=false, never throws. */
    @Test
    void absentGapForUncoveredExpectationFails() {
        AgentTaskScore score = scorer.scoreUncovered(result(List.of()), EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains(UNUSED));
    }

    /** (3) malformed — gap present but WRONG reason → passed=false, missing notes the reason mismatch. */
    @Test
    void wrongReasonFails() {
        RecommendTestsResult result = result(List.of(CoverageGap.notIndexed(UNUSED)));

        AgentTaskScore score = scorer.scoreUncovered(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m ->
                assertThat(m).contains("reason").contains("no-test-link"));
    }

    /** (4) boundary — gap with the RIGHT reason but a DIFFERENT artifact id → not counted, passed=false. */
    @Test
    void rightReasonWrongIdIsNotCounted() {
        RecommendTestsResult result = result(List.of(
                CoverageGap.noTestLink("java.method:com.example.scorecard.FooService#other()")));

        AgentTaskScore score = scorer.scoreUncovered(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains(UNUSED));
    }

    /** (5) NEGATIVE CONTROL — covered subject with NO gap → honest-no-gap PASS. */
    @Test
    void coveredSubjectWithNoGapPasses() {
        AgentTaskScore score = scorer.scoreCovered(result(List.of()), EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.evidence()).anySatisfy(e ->
                assertThat(e).contains(LOADFOO).contains("no-gap"));
    }

    /** Covered subject that DOES report a (false) gap → the covered-control fails. */
    @Test
    void coveredSubjectWithFalseGapFails() {
        RecommendTestsResult result = result(List.of(CoverageGap.noTestLink(LOADFOO)));

        AgentTaskScore score = scorer.scoreCovered(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains(LOADFOO));
    }

    private static RecommendTestsResult result(List<CoverageGap> gaps) {
        return new RecommendTestsResult("ok", null, List.of(), List.of(), List.of(), gaps,
                java.util.Map.of(), 0, java.util.Map.of(), false, 0, false, 0, null,
                RecommendTestsResult.CAVEAT, "a1", "g1");
    }
}
