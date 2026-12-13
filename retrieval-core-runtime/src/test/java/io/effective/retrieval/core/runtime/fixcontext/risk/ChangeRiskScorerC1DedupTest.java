package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T010 / gate-2 C-1/C-3 + gate-3 I1 CRITICAL) — the uncertainty {@code u} is a DISTINCT-edge
 * union at edge identity, NEVER {@code heuristic + unresolvedReceiver} summed. A callee that is BOTH HEURISTIC
 * and declaring-class-fallback counts ONCE (the {@code savePatient} probe shape); a DISTINCT
 * {@code candidateCount>1} edge fires {@code UNRESOLVED_CANDIDATES} separately.
 */
class ChangeRiskScorerC1DedupTest {

    private final ChangeRiskScorer scorer = new ChangeRiskScorer();

    private SubScore uncertainty(ScorerInputs in) {
        return scorer.score(in, ChangeRiskWeights.DEFAULT, List.of()).subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_UNCERTAINTY)).findFirst().orElseThrow();
    }

    /** savePatient: 1 HEURISTIC declaring-class-fallback callee → u=1 → 25, HEURISTIC_LINKS_ONLY, NOT summed. */
    @Test
    void heuristicDeclaringClassFallbackCalleeCountsOnce() {
        Neighbor dcf = RiskFixtures.heuristicDcf("java.method:org.openmrs.dao#save");
        SubScore s = uncertainty(new ScorerInputs(1, 0, 42, false, false, false,
                List.of(), List.of(dcf), 0));
        assertThat(s.score()).isEqualTo(25);
        assertThat(s.reasons()).containsExactly(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
        // The SAME edge is HEURISTIC AND declaring-class-fallback; it must NOT also fire UNRESOLVED_CANDIDATES.
        assertThat(s.reasons()).doesNotContain(ChangeRiskCodes.UNRESOLVED_CANDIDATES);
    }

    /** A heuristic-dcf callee with candidateCount>1 STILL counts once (in the u set, no separate unresolved). */
    @Test
    void heuristicDcfWithMultiCandidateStillNotDoubleCounted() {
        Neighbor dcfMulti = new Neighbor("java.method:x#y", "java.method", "y", "HEURISTIC",
                "declaring-class-fallback", 4, false);
        SubScore s = uncertainty(new ScorerInputs(1, 0, 1, false, false, false,
                List.of(), List.of(dcfMulti), 0));
        assertThat(s.score()).isEqualTo(25); // u = 1, not 2
        assertThat(s.reasons()).containsExactly(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
        assertThat(s.reasons()).doesNotContain(ChangeRiskCodes.UNRESOLVED_CANDIDATES);
    }

    /** A DISTINCT candidateCount>1 edge (NOT heuristic/dcf) fires UNRESOLVED_CANDIDATES separately. */
    @Test
    void distinctMultiCandidateEdgeFiresUnresolvedCandidates() {
        Neighbor multi = RiskFixtures.multiCandidate("java.method:iface#impl");
        SubScore s = uncertainty(new ScorerInputs(1, 0, 1, false, false, false,
                List.of(), List.of(multi), 0));
        // multi is not in the heuristic/dcf set → u counts 0 edges, but UNRESOLVED_CANDIDATES still fires.
        assertThat(s.reasons()).contains(ChangeRiskCodes.UNRESOLVED_CANDIDATES);
        assertThat(s.reasons()).doesNotContain(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
    }

    /** A heuristic-dcf edge AND a distinct multi-candidate edge → both reasons, u counts each edge once. */
    @Test
    void distinctEdgesBothCountedButNeverSummedOnSameEdge() {
        Neighbor dcf = RiskFixtures.heuristicDcf("java.method:a#1");
        Neighbor multi = RiskFixtures.multiCandidate("java.method:b#2");
        SubScore s = uncertainty(new ScorerInputs(1, 0, 1, false, false, false,
                List.of(), List.of(dcf, multi), 0));
        assertThat(s.score()).isEqualTo(25); // u = 1 (only the dcf edge); multi is unresolved-distinct, not in u
        assertThat(s.reasons()).contains(
                ChangeRiskCodes.HEURISTIC_LINKS_ONLY, ChangeRiskCodes.UNRESOLVED_CANDIDATES);
    }
}
