package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterSnapshot;
import java.nio.file.Path;
import java.util.List;

/** Compatibility convenience calls plus explicit outcomes for diagnostic-aware consumers. */
public class ClusterPersistence {
    private final ClusterStateStore store;

    public ClusterPersistence() { this(new ClusterStateStore()); }
    ClusterPersistence(ClusterStateStore store) { this.store = java.util.Objects.requireNonNull(store); }

    public void save(Path workspaceDir, ClusterSnapshot snapshot, List<ClusterLineageEntry> lineageEntries) {
        var outcome = publish(workspaceDir, snapshot, lineageEntries, null);
        if (!outcome.warnings().isEmpty()) {
            throw outcome.warnings().getFirst();
        }
    }

    public ClusterSnapshot load(Path workspaceDir) {
        var outcome = loadDetailed(workspaceDir);
        if (outcome.available()) {
            return outcome.snapshot();
        }
        if (outcome.failure() != null) {
            throw outcome.failure();
        }
        throw new ClusterSnapshotLoadException(ClusterSnapshotLoadException.Operation.LOAD,
                ClusterSnapshotLoadException.Category.ABSENT_COMPONENT, "Cluster state is absent", null,
                false, false, false);
    }

    public ClusterStateStore.LoadOutcome loadDetailed(Path workspaceDir) { return store.load(workspaceDir); }
    public ClusterStateStore.PublishOutcome publish(Path workspaceDir, ClusterSnapshot snapshot,
                                                    List<ClusterLineageEntry> lineage, String projectionSignature) {
        return store.publish(workspaceDir, snapshot, lineage, projectionSignature);
    }
    public ClusterStateStore.InvalidationOutcome invalidate(Path workspaceDir) { return store.invalidate(workspaceDir); }

    ClusterStateStore.PublishOutcome resetPending(Path workspaceDir, ClusterSnapshot snapshot,
                                                  List<ClusterLineageEntry> lineage, String projectionSignature) {
        return store.resetPending(workspaceDir, snapshot, lineage, projectionSignature);
    }
}
