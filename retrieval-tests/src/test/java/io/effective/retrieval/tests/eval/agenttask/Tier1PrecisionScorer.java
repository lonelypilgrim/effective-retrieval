package io.effective.retrieval.tests.eval.agenttask;

import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.Tier1PrecisionExpectation;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 170 — row {@code tests.tier1Precision} (US3/FR-008). Pure, side-effect-free scorer that
 * measures Tier-1 HONESTY over a SERVED {@link RecommendTestsResult}:
 *
 * <ul>
 *   <li>Tier-1 is defined PER-TEST as {@code tier() == Tier.CALL_EVIDENCE} (NOT mere
 *       {@code directEvidenceTests} membership, which also holds {@code class-naming} tier tests — a
 *       scorer counting a naming-only test as Tier-1 would FAIL this row by design);</li>
 *   <li>numerator = count of Tier-1 tests with a GENUINE call-evidence {@code coversArtifacts} entry
 *       for the subject; denominator = count of all returned tests with {@code tier()==CALL_EVIDENCE};</li>
 *   <li>P@k = numerator ÷ denominator; a 0 denominator yields a defined honest zero (no divide-by-zero).</li>
 * </ul>
 *
 * <p>Evidence cites each Tier-1 test's {@code testId()/tier()/confidence()}.
 */
public final class Tier1PrecisionScorer {

    public AgentTaskScore score(RecommendTestsResult result, Tier1PrecisionExpectation expectation) {
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        List<RecommendedTest> tests = result == null ? List.of() : result.directEvidenceTests();
        List<RecommendedTest> tier1 = tests.stream()
                .filter(t -> t.tier() == Tier.CALL_EVIDENCE)
                .toList();

        if (tier1.isEmpty()) {
            missing.add("no Tier-1 (call-evidence) test returned for " + expectation.subjectId());
            return new AgentTaskScore("tests.tier1Precision", false, 0.0,
                    List.of("tier1Count=0"), missing);
        }

        int genuine = 0;
        for (RecommendedTest t : tier1) {
            boolean coversSubject = t.coversArtifacts().stream()
                    .anyMatch(c -> c.tier() == Tier.CALL_EVIDENCE
                            && expectation.subjectId().equals(c.artifactId()));
            evidence.add("tier1Test=" + t.testId() + "|tier=" + t.tier().label()
                    + "|confidence=" + t.confidence() + "|coversSubject=" + coversSubject);
            if (coversSubject) {
                genuine++;
            } else {
                missing.add("tier1Test-without-genuine-covers=" + t.testId());
            }
        }

        double pak = (double) genuine / tier1.size();
        evidence.add("P@k=" + pak + "(" + genuine + "/" + tier1.size() + ")");
        boolean passed = genuine == tier1.size() && missing.isEmpty();
        return new AgentTaskScore("tests.tier1Precision", passed, pak, evidence, missing);
    }
}
