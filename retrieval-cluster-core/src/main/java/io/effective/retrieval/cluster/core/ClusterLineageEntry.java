package io.effective.retrieval.cluster.core;

import java.util.List;

/**
 * One lineage event between a prior cluster snapshot and the current clusters (feature 444, GPH-01).
 *
 * <p>Lineage is read from the bipartite overlap graph. An edge (P, C) exists iff prior P and current C
 * share at least one entrypoint, weighted by the Jaccard of their entrypoint sets. With S(P) as P's
 * successors and Pred(C) as C's predecessors:
 * <ul>
 *   <li>{@code SPLIT(P, S(P), max J)}: |S(P)| ≥ 2. {@code newIds} lists the successors in current order.
 *   <li>{@code STABLE(P, [C], J)} when J ≥ 0.65, otherwise {@code DRIFT(P, [C], J)}: |S(P)| = 1 = {C}
 *       and |Pred(C)| = 1.
 *   <li>{@code MERGE(Pi, [C], J(Pi, C))}, one per predecessor in prior order: |Pred(C)| ≥ 2. A prior whose
 *       only successor is such a C gets no entry of its own.
 *   <li>{@code NEW(null, [C], 0.0)}: |Pred(C)| = 0. A prior with no successor emits nothing.
 * </ul>
 * A many-to-many component reports both its SPLITs and its MERGEs, so one pair may appear twice.
 *
 * <p>Order: prior-driven entries (SPLIT, STABLE, DRIFT) come first, sorted by the current-order position of
 * the prior's first successor, with ties broken by prior order. Then one pass over currents in current order
 * emits MERGE and NEW entries, interleaved.
 *
 * <p>Compatibility: the vocabulary was clarified in place, not versioned. Pre-444 generations may carry
 * inverted labels: {@code MERGE} for a split, and {@code SPLIT} for a weak one-to-one match. They have no
 * {@code DRIFT} and no real merges. Readers accept any event text.
 */
public record ClusterLineageEntry(
    String priorId,
    List<String> newIds,
    String event,
    double jaccardScore
) {
    public ClusterLineageEntry {
        newIds = newIds == null ? List.of() : List.copyOf(newIds);
    }
}
