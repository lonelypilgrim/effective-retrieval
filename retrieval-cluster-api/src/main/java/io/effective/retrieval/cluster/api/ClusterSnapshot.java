package io.effective.retrieval.cluster.api;

import java.util.List;
import java.util.Map;

public record ClusterSnapshot(
    String version,
    String generationId,
    int clusterCount,
    int artifactCount,
    List<ClusterRecord> clusters,
    Map<String, ClusterMembership> memberships
) {
    public ClusterSnapshot {
        clusters = clusters == null ? List.of() : List.copyOf(clusters);
        memberships = memberships == null ? Map.of() : Map.copyOf(memberships);
    }
}
