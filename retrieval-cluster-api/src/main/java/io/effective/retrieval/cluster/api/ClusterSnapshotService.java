package io.effective.retrieval.cluster.api;

import java.util.List;
import java.util.Optional;

public interface ClusterSnapshotService {
    Optional<ClusterRecord> findById(String clusterId);
    Optional<ClusterMembership> membershipFor(String artifactId);
    List<ClusterRecord> all();
    boolean isStale();
}
