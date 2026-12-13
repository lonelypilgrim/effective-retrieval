package io.effective.retrieval.graph.snapshot;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Request-local eligible edges already examined by a bounded walk; never reads snapshot adjacency. */
final class ScannedDirectedGraph {
    private final Map<String, Set<String>> outgoing = new HashMap<>();

    void addEdge(String source, String target) {
        outgoing.computeIfAbsent(source, ignored -> new HashSet<>()).add(target);
    }

    boolean hasCycle() {
        Map<String, Integer> indegree = new HashMap<>();
        outgoing.forEach((source, targets) -> {
            indegree.putIfAbsent(source, 0);
            targets.forEach(target -> indegree.merge(target, 1, Integer::sum));
        });
        ArrayDeque<String> ready = new ArrayDeque<>();
        indegree.forEach((node, degree) -> {
            if (degree == 0) ready.addLast(node);
        });
        int removed = 0;
        while (!ready.isEmpty()) {
            String node = ready.removeFirst();
            removed++;
            for (String target : outgoing.getOrDefault(node, Set.of())) {
                if (indegree.compute(target, (ignored, degree) -> degree - 1) == 0) {
                    ready.addLast(target);
                }
            }
        }
        // Iterative topological elimination handles long chains without recursion. Parallel relations
        // share an endpoint pair; reconvergence can increase indegree but cannot leave a cycle behind.
        return removed != indegree.size();
    }
}
