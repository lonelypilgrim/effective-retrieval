package io.effective.retrieval.cluster.core;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class WCCClusterAlgorithm implements ClusterAlgorithmProvider {

    @Override
    public Map<String, String> assignComponents(ClusteringGraph graph, ClusteringConfig config) {
        UnionFind uf = new UnionFind(graph.allArtifactIds);

        for (Map.Entry<String, Map<String, Double>> entry : graph.adjacency.entrySet()) {
            String source = entry.getKey();
            for (Map.Entry<String, Double> edge : entry.getValue().entrySet()) {
                if (edge.getValue() >= config.connectivityThreshold()) {
                    uf.union(source, edge.getKey());
                }
            }
        }

        // Union parents are traversal details and may even be unowned external endpoints.
        // Label each component by its minimum owned member, retaining the same connectivity.
        List<String> ownedIds = graph.allArtifactIds.stream().sorted().toList();
        Map<String, String> minimumOwnedByRoot = new HashMap<>();
        for (String id : ownedIds) {
            minimumOwnedByRoot.putIfAbsent(uf.find(id), id);
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (String id : ownedIds) {
            result.put(id, minimumOwnedByRoot.get(uf.find(id)));
        }
        return result;
    }

    private static class UnionFind {
        private final Map<String, String> parent = new HashMap<>();
        private final Map<String, Integer> rank = new HashMap<>();

        UnionFind(java.util.Set<String> nodes) {
            for (String node : nodes) {
                parent.put(node, node);
                rank.put(node, 0);
            }
        }

        String find(String x) {
            if (!parent.getOrDefault(x, x).equals(x)) {
                parent.put(x, find(parent.get(x))); // path compression
            }
            return parent.getOrDefault(x, x);
        }

        void union(String x, String y) {
            String rx = find(x), ry = find(y);
            if (rx.equals(ry)) return;
            int rankX = rank.getOrDefault(rx, 0), rankY = rank.getOrDefault(ry, 0);
            if (rankX < rankY) {
                String tmp = rx;
                rx = ry;
                ry = tmp;
            }
            parent.put(ry, rx);
            if (rankX == rankY) rank.put(rx, rankX + 1);
        }
    }
}
