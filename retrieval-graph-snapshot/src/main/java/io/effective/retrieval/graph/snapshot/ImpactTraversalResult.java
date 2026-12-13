package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import java.util.Set;

/**
 * The reverse-dependency traversal result for the {@code impact} lane.
 *
 * <p>CG2 (Feature 274, D4): {@code budgetExhausted} + {@code nodesVisited} are ADDITIVE (last-position).
 * The impact lane previously carried only {@code cycleDetected} and had no node-visit budget surface; the
 * polymorphic union (FR-008/FR-008a) requires a bounded impact lane that truncates honestly, surfaced as
 * the {@code impact.search_budget_exhausted} diagnostic (mirroring {@code trace.search_budget_exhausted}).
 * The legacy 2-arg constructor is retained for back-compat call sites (defaults: not exhausted, 0 visited).
 *
 * <p>Feature 492 (research R4): {@code leafRows} is the ids whose served row came from a {@code defaultWalk: leaf}
 * link, whether or not the walk also expanded them farther away. The roll-up merge uses it to prefer an unmarked row
 * at equal distance. Additive,
 * last-position; the 4-arg constructor gives an empty set.
 */
public record ImpactTraversalResult(List<ImpactHop> hops, boolean cycleDetected, boolean budgetExhausted,
        int nodesVisited, Set<String> leafRows, Set<String> depthFrontier) {
    public ImpactTraversalResult {
        hops = List.copyOf(hops == null ? List.of() : hops);
        leafRows = leafRows == null ? Set.of() : Set.copyOf(leafRows);
        depthFrontier = depthFrontier == null ? Set.of() : Set.copyOf(depthFrontier);
    }

    /**
     * Feature 512 (FR-003): {@code depthFrontier} is the ids at depth {@code maxDepth} whose next step would add a
     * row, so it is non-empty exactly when the reply would gain a row at {@code maxDepth + 1}. Additive,
     * last-position; this pre-512 form gives an empty set.
     */
    public ImpactTraversalResult(List<ImpactHop> hops, boolean cycleDetected, boolean budgetExhausted,
            int nodesVisited, Set<String> leafRows) {
        this(hops, cycleDetected, budgetExhausted, nodesVisited, leafRows, Set.of());
    }

    public ImpactTraversalResult(List<ImpactHop> hops, boolean cycleDetected, boolean budgetExhausted,
            int nodesVisited) {
        this(hops, cycleDetected, budgetExhausted, nodesVisited, Set.of());
    }

    /** Back-compat constructor for call sites that predate the CG2 bound surface (D4). */
    public ImpactTraversalResult(List<ImpactHop> hops, boolean cycleDetected) {
        this(hops, cycleDetected, false, 0);
    }
}
