package io.effective.retrieval.cluster.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

class ClusteringGraph {
    final Map<String, Map<String, Double>> adjacency;
    final Set<String> hubArtifactIds;
    final Set<String> allArtifactIds;

    ClusteringGraph(Map<String, Map<String, Double>> adjacency,
                    Set<String> hubArtifactIds,
                    Set<String> allArtifactIds) {
        // Deep defensive copy: copy outer map and inner weight maps
        Map<String, Map<String, Double>> defensiveCopy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Double>> e : adjacency.entrySet()) {
            defensiveCopy.put(e.getKey(), Map.copyOf(e.getValue()));
        }
        this.adjacency = Map.copyOf(defensiveCopy);
        this.hubArtifactIds = Set.copyOf(hubArtifactIds);
        this.allArtifactIds = Set.copyOf(allArtifactIds);
    }
}
