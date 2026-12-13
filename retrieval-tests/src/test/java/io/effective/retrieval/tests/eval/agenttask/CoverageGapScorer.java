package io.effective.retrieval.tests.eval.agenttask;

import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CoverageGapExpectation;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 170 — row {@code tests.coverageGap} (US4/FR-009). Pure, side-effect-free scorer that measures
 * coverage-gap recall over a SERVED {@link RecommendTestsResult}, in two modes:
 *
 * <ul>
 *   <li>{@link #scoreUncovered} — for the indexed-but-uncovered subject, asserts {@code coverageGaps()}
 *       contains an entry whose {@code artifactId()} equals the expected uncovered id AND whose
 *       {@code reason()} equals {@code CoverageGap.REASON_NO_TEST_LINK} ({@code "no-test-link"});</li>
 *   <li>{@link #scoreCovered} — for the covered control subject, asserts NO gap is reported for it (no
 *       false gap).</li>
 * </ul>
 *
 * <p>Both modes cite the gap id + reason as evidence and never throw on empty input.
 */
public final class CoverageGapScorer {

    public AgentTaskScore scoreUncovered(RecommendTestsResult result, CoverageGapExpectation expectation) {
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        List<CoverageGap> gaps = result == null ? List.of() : result.coverageGaps();
        CoverageGap matched = gaps.stream()
                .filter(g -> expectation.uncoveredSubjectId().equals(g.artifactId())
                        && CoverageGap.REASON_NO_TEST_LINK.equals(g.reason()))
                .findFirst().orElse(null);

        if (matched != null) {
            evidence.add("gap=" + matched.artifactId() + "|reason=" + matched.reason());
            return new AgentTaskScore("tests.coverageGap", true, 1.0, evidence, missing);
        }

        // Report what was actually present so a reason/id mismatch is auditable, never a silent pass.
        CoverageGap byId = gaps.stream()
                .filter(g -> expectation.uncoveredSubjectId().equals(g.artifactId()))
                .findFirst().orElse(null);
        if (byId != null) {
            missing.add("gap=" + expectation.uncoveredSubjectId()
                    + " expected reason=no-test-link but was=" + byId.reason());
            evidence.add("gap-present-wrong-reason=" + byId.artifactId() + "|reason=" + byId.reason());
        } else {
            missing.add("gap-absent=" + expectation.uncoveredSubjectId() + "(expected reason=no-test-link)");
            evidence.add("coverageGaps=" + gaps.stream().map(CoverageGap::artifactId).toList());
        }
        return new AgentTaskScore("tests.coverageGap", false, 0.0, evidence, missing);
    }

    public AgentTaskScore scoreCovered(RecommendTestsResult result, CoverageGapExpectation expectation) {
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        List<CoverageGap> gaps = result == null ? List.of() : result.coverageGaps();
        boolean falseGap = gaps.stream()
                .anyMatch(g -> expectation.coveredControlSubjectId().equals(g.artifactId()));

        if (falseGap) {
            missing.add("false-gap=" + expectation.coveredControlSubjectId() + "(covered method must report no gap)");
            return new AgentTaskScore("tests.coverageGap.coveredControl", false, 0.0,
                    List.of("falseGap=" + expectation.coveredControlSubjectId()), missing);
        }
        evidence.add("covered=" + expectation.coveredControlSubjectId() + "|no-gap");
        return new AgentTaskScore("tests.coverageGap.coveredControl", true, 1.0, evidence, missing);
    }
}
