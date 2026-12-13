package io.effective.retrieval.graph.snapshot;

import java.util.Objects;
import java.util.Optional;

/**
 * Bounded outcome of {@link GraphTraversalService#findPathWithin}. Feature 123: the shortest-path search
 * is now bounded by a global visited set plus a node-visit budget, so a hard or unreachable pair can no
 * longer enumerate exponentially many partial paths (the row-066 {@code trace_path} hang).
 *
 * <p>{@code path} present and {@code budgetExhausted} are mutually exclusive: a found path is never
 * budget-exhausted, and a budget-exhausted search never carries a path. {@code nodesVisited} is the number
 * of distinct nodes added to the visited set ({@code visited.size()}) at termination — consistent with
 * {@link GraphTraversalService#findImpacted}'s visited semantics — and is deterministic for a given
 * snapshot + query (no wall-clock dependence).
 */
public record PathSearchResult(Optional<GraphPath> path, boolean budgetExhausted, int nodesVisited) {

    public PathSearchResult {
        Objects.requireNonNull(path, "path");
        if (path.isPresent() && budgetExhausted) {
            throw new IllegalArgumentException("a found path cannot also be budget-exhausted");
        }
        if (nodesVisited < 0) {
            throw new IllegalArgumentException("nodesVisited must be >= 0");
        }
    }

    /** A shortest path was found within depth and budget. */
    public static PathSearchResult found(GraphPath path, int nodesVisited) {
        return new PathSearchResult(Optional.of(path), false, nodesVisited);
    }

    /** The search completed without exhausting the budget and found no path within depth. */
    public static PathSearchResult noPath(int nodesVisited) {
        return new PathSearchResult(Optional.empty(), false, nodesVisited);
    }

    /** The search stopped because the node-visit budget was reached. */
    public static PathSearchResult budgetExhausted(int nodesVisited) {
        return new PathSearchResult(Optional.empty(), true, nodesVisited);
    }

    /** Degenerate result for invalid input (blank/null ids, null snapshot, negative depth). */
    public static PathSearchResult empty() {
        return new PathSearchResult(Optional.empty(), false, 0);
    }
}
