package io.effective.retrieval.graph.snapshot;

import java.util.HashSet;
import java.util.Set;

/** Request-local distinct-node admission shared by the polymorphic and general impact walks. */
final class GraphNodeBudget {
    private final int limit;
    private final Set<String> admitted = new HashSet<>();
    private boolean exhausted;

    GraphNodeBudget(int limit) {
        this.limit = limit;
    }

    boolean admit(String id) {
        if (admitted.contains(id)) {
            return true;
        }
        if (admitted.size() >= limit) {
            exhausted = true;
            return false;
        }
        admitted.add(id);
        return true;
    }

    int nodesVisited() {
        return admitted.size();
    }

    boolean exhausted() {
        return exhausted;
    }
}
