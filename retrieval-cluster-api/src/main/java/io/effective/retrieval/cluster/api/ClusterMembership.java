package io.effective.retrieval.cluster.api;

import java.util.List;

public record ClusterMembership(
    String artifactId,
    String primaryClusterId,
    List<String> secondaryClusterIds,
    double membershipWeight
) {
    public ClusterMembership {
        secondaryClusterIds = secondaryClusterIds == null ? List.of() : List.copyOf(secondaryClusterIds);
    }
}
