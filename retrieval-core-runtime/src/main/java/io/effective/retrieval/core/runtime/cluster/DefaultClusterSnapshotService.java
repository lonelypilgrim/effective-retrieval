package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import java.util.List;
import java.util.Optional;

public class DefaultClusterSnapshotService implements ClusterSnapshotService {

    private final ClusterSnapshot snapshot;
    private final String currentGraphGenerationId;

    public DefaultClusterSnapshotService(ClusterSnapshot snapshot, String currentGraphGenerationId) {
        this.snapshot = snapshot;
        this.currentGraphGenerationId = currentGraphGenerationId;
    }

    @Override
    public Optional<ClusterRecord> findById(String clusterId) {
        return snapshot.clusters().stream()
                .filter(c -> c.id().equals(clusterId))
                .findFirst();
    }

    @Override
    public Optional<ClusterMembership> membershipFor(String artifactId) {
        return Optional.ofNullable(snapshot.memberships().get(artifactId));
    }

    @Override
    public List<ClusterRecord> all() {
        return snapshot.clusters();
    }

    @Override
    public boolean isStale() {
        return !snapshot.generationId().equals(currentGraphGenerationId);
    }
}
