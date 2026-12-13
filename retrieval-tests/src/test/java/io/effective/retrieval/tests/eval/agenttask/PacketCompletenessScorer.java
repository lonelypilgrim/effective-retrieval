package io.effective.retrieval.tests.eval.agenttask;

import io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CompletenessExpectation;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 170 — row {@code packet.completeness} (US1/FR-006). Pure, side-effect-free scorer that
 * measures, over a SERVED {@link FixContextPacket}, that the change packet contains the three required
 * facets with a FIXED denominator (3) so a future facet disappearance lowers the fraction and fails the
 * row:
 *
 * <ol>
 *   <li>the genuine Tier-1 call-evidence test — {@code testView().mandatoryTests()} contains a test
 *       whose {@code testId()} equals the expected (anchored) Tier-1 test id;</li>
 *   <li>caller tier membership — {@code tierMembership()} contains the expected caller-tier section;</li>
 *   <li>negative-constraint posture — {@code negativeConstraints()} is non-null (clean OR constrained;
 *       presence is the facet, not constrainedness).</li>
 * </ol>
 *
 * <p>The report's fourth facet {@code tables} is N/A for the non-DB plain-Java idiom — recorded
 * explicitly as not-applicable in the evidence ({@code "tables=N/A"}), NEVER silently dropped. Empty /
 * malformed packets yield a defined low score, never a throw (Edge Case "Empty payload").
 */
public final class PacketCompletenessScorer {

    public AgentTaskScore score(FixContextPacket packet, CompletenessExpectation expectation) {
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int present = 0;

        // Facet 1 — the genuine Tier-1 call-evidence test by its anchored id.
        ChangePacketTestView view = packet == null ? null : packet.testView();
        boolean tier1Present = view != null && view.mandatoryTests().stream()
                .map(RecommendedTest::testId)
                .anyMatch(id -> expectation.tier1TestId().equals(id));
        if (tier1Present) {
            present++;
            evidence.add("tier1=" + expectation.tier1TestId());
        } else {
            missing.add("tier1=" + expectation.tier1TestId());
        }

        // Facet 2 — caller tier membership.
        boolean callerTier = packet != null && packet.tierMembership().contains(expectation.callerTierSection());
        if (callerTier) {
            present++;
            evidence.add("tierMembership=" + expectation.callerTierSection());
        } else {
            missing.add("tierMembership=" + expectation.callerTierSection());
        }

        // Facet 3 — negative-constraint posture present (clean or constrained).
        boolean posture = packet != null && packet.negativeConstraints() != null;
        if (posture) {
            present++;
            evidence.add("negativeConstraints=present(clean="
                    + packet.negativeConstraints().clean() + ")");
        } else {
            missing.add("negativeConstraints=absent");
        }

        // Facet 4 (tables) is N/A for the plain-Java idiom — recorded, never counted toward the denominator.
        evidence.add("tables=N/A");

        double fraction = (double) present / expectation.facetDenominator();
        boolean passed = present == expectation.facetDenominator() && missing.isEmpty();
        return new AgentTaskScore("packet.completeness", passed, fraction, evidence, missing);
    }
}
