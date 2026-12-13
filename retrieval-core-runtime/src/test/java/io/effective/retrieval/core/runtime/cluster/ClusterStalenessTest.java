package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClusterStalenessTest {

    @Test
    void isStaleWhenGenerationIdsMismatch() {
        ClusterSnapshot snapshot = new ClusterSnapshot(
            "cluster-snapshot.v1", "gen-1", 0, 0, List.of(), Map.of()
        );
        DefaultClusterSnapshotService service = new DefaultClusterSnapshotService(snapshot, "gen-2");

        assertThat(service.isStale()).isTrue();
    }

    @Test
    void isNotStaleWhenGenerationIdsMatch() {
        ClusterSnapshot snapshot = new ClusterSnapshot(
            "cluster-snapshot.v1", "gen-1", 0, 0, List.of(), Map.of()
        );
        DefaultClusterSnapshotService service = new DefaultClusterSnapshotService(snapshot, "gen-1");

        assertThat(service.isStale()).isFalse();
    }

    @Test
    void allReturnsEmptyListWhenNoCluster() {
        ClusterSnapshot snapshot = new ClusterSnapshot(
            "cluster-snapshot.v1", "gen-1", 0, 0, List.of(), Map.of()
        );
        DefaultClusterSnapshotService service = new DefaultClusterSnapshotService(snapshot, "gen-1");

        assertThat(service.all()).isEmpty();
    }

    @Test
    void membershipForReturnsEmptyWhenArtifactNotPresent() {
        ClusterSnapshot snapshot = new ClusterSnapshot(
            "cluster-snapshot.v1", "gen-1", 0, 0, List.of(), Map.of()
        );
        DefaultClusterSnapshotService service = new DefaultClusterSnapshotService(snapshot, "gen-1");

        assertThat(service.membershipFor("unknown.artifact:id")).isEmpty();
    }
}
