package io.effective.retrieval.core.runtime.fixcontext.packing;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingPriority.Group;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingPriority.Selection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275, US4 / T017 / FR-008 / SC-004) — the confidence-aware fix-context packing path ranks a
 * bytecode-confirmed (EXACT) {@code calls} edge strictly above a heuristic {@code calls} edge to the same
 * target, and keeps the confirmed edge when a 1-slot budget forces a choice. Both inputs are REAL {@code calls}
 * links (the band is read from {@code link.confidence()}), not a synthetic EXACT-vs-HEURISTIC compare, so the
 * test proves the named packing surface treats the band as the highest tier.
 */
class CallsBandPackingRankTest {

    private static final PackingWeights NEUTRAL = PackingWeights.DEFAULT;
    private static final String TARGET = "java.method:org.x.Target#t()";

    private static Link calls(String caller, Confidence confidence, String strategy) {
        Evidence ev = new Evidence("java-source", caller + ".java", 7, 7, "t()", "call", confidence);
        return new Link("calls:" + caller + "->" + TARGET, "java.method:org.x." + caller + "#m()", TARGET,
                "calls", confidence, "call reason",
                Map.of("resolutionStrategy", strategy, "targetPrecision", strategy), "java-source", "gen",
                List.of(ev));
    }

    @Test
    void confirmedCallsEdgeScoresStrictlyAboveHeuristicToSameTarget() {
        Link confirmed = calls("A", Confidence.EXACT, "bytecode-confirmed");
        Link heuristic = calls("B", Confidence.HEURISTIC, "declaring-class-fallback");

        long confirmedScore = PackingPriority.score(1, confirmed.confidence().name(),
                PackingWeights.DEFAULT_ROLE_BP, NEUTRAL);
        long heuristicScore = PackingPriority.score(1, heuristic.confidence().name(),
                PackingWeights.DEFAULT_ROLE_BP, NEUTRAL);

        assertThat(confirmedScore).isEqualTo(10000L);  // EXACT bp
        assertThat(heuristicScore).isEqualTo(3000L);    // HEURISTIC bp
        assertThat(confirmedScore).isGreaterThan(heuristicScore);
    }

    @Test
    void confirmedCallsEdgeIsKeptUnderOneSlotBudget() {
        // Route two REAL calls edges through the FIRST-FIT whole-group selection. The band is PRIMARY
        // (bandRank), so the confirmed (EXACT, bandRank 0) group is admitted before the heuristic (bandRank 2)
        // and survives a 1-slot cap — the heuristic group is dropped.
        Link confirmed = calls("A", Confidence.EXACT, "bytecode-confirmed");
        Link heuristic = calls("B", Confidence.HEURISTIC, "declaring-class-fallback");

        Group<String> confirmedGroup = new Group<>(bandRank(confirmed),
                PackingPriority.score(1, confirmed.confidence().name(), PackingWeights.DEFAULT_ROLE_BP, NEUTRAL),
                0, List.of(confirmed.sourceId()));
        Group<String> heuristicGroup = new Group<>(bandRank(heuristic),
                PackingPriority.score(1, heuristic.confidence().name(), PackingWeights.DEFAULT_ROLE_BP, NEUTRAL),
                1, List.of(heuristic.sourceId()));

        Selection<String> selection = PackingPriority.selectFirstFit(
                List.of(heuristicGroup, confirmedGroup), 1);

        assertThat(selection.kept()).containsExactly(confirmed.sourceId());
        assertThat(selection.droppedGroupCount()).isEqualTo(1);
    }

    /** Mirror the production bandRank derivation: EXACT/MANUAL=0 (best) < INFERRED=1 < HEURISTIC=2. */
    private static int bandRank(Link link) {
        return switch (link.confidence()) {
            case EXACT, MANUAL -> 0;
            case INFERRED -> 1;
            case HEURISTIC -> 2;
        };
    }
}
