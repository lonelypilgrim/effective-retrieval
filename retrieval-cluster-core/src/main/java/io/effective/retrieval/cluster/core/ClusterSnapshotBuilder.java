package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;

import java.util.List;
import java.util.Map;

public class ClusterSnapshotBuilder {

    public ClusterSnapshot build(List<ClusterRecord> clusters,
                                  Map<String, ClusterMembership> memberships,
                                  String generationId) {
        return new ClusterSnapshot(
            "cluster-snapshot.v1",
            generationId,
            clusters.size(),
            memberships.size(),
            clusters,
            memberships
        );
    }
}
