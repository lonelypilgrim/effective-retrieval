package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275, US4 / T018 / FR-008 / SC-004) — the review-packet ranking surface ({@link ReviewPacketWire#confidenceRank})
 * ranks a bytecode-confirmed (EXACT) {@code calls} edge strictly before a heuristic {@code calls} edge to the
 * same target. The band is read from the REAL {@code calls} link's {@code confidence()} (not a synthetic
 * comparison), so the test proves the named ranking surface treats the band as the highest tier.
 */
class CallsBandReviewRankTest {

    private static final String TARGET = "java.method:org.x.Target#t()";

    private static Link calls(String caller, Confidence confidence, String strategy) {
        Evidence ev = new Evidence("java-source", caller + ".java", 7, 7, "t()", "call", confidence);
        return new Link("calls:" + caller + "->" + TARGET, "java.method:org.x." + caller + "#m()", TARGET,
                "calls", confidence, "call reason",
                Map.of("resolutionStrategy", strategy, "targetPrecision", strategy), "java-source", "gen",
                List.of(ev));
    }

    @Test
    void confirmedCallsEdgeOutranksHeuristicAtReviewPacketRank() {
        Link confirmed = calls("A", Confidence.EXACT, "bytecode-confirmed");
        Link heuristic = calls("B", Confidence.HEURISTIC, "declaring-class-fallback");

        int confirmedRank = ReviewPacketWire.confidenceRank(confirmed.confidence());
        int heuristicRank = ReviewPacketWire.confidenceRank(heuristic.confidence());

        assertThat(confirmedRank).isEqualTo(0);  // best slot
        assertThat(heuristicRank).isEqualTo(2);
        assertThat(confirmedRank).isLessThan(heuristicRank); // lower rank == higher priority
    }

    @Test
    void rankSortPlacesConfirmedCallsEdgeFirst() {
        // Sorting the two real calls edges by the review-packet rank orders the confirmed edge strictly first.
        Link confirmed = calls("A", Confidence.EXACT, "bytecode-confirmed");
        Link heuristic = calls("B", Confidence.HEURISTIC, "declaring-class-fallback");

        List<Link> sorted = List.of(heuristic, confirmed).stream()
                .sorted(Comparator.comparingInt(l -> ReviewPacketWire.confidenceRank(l.confidence())))
                .toList();

        assertThat(sorted).containsExactly(confirmed, heuristic);
    }
}
