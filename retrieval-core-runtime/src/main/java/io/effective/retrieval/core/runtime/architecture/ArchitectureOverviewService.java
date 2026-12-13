package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.cluster.ClusterStateLoader.LoadedCluster;
import java.util.List;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Feature 111 — the thin shared facade behind BOTH the {@code get_architecture} MCP tool and the
 * {@code architecture} CLI command (constitution V: one service, two surfaces — mirrors 105's
 * {@code SourceContentSearchService}). It resolves the active snapshot + manifest (+ a nullable cluster
 * service) per call via the SAME stores the existing read tools use and delegates composition to the pure
 * {@link ArchitectureReadModel}.
 *
 * <p>Stateless. Never throws: an unbound project / missing/unreadable snapshot returns the
 * {@code architecture.not_indexed} envelope (FR-010/FR-013), mirroring {@code ClusterRetrievalService}'s
 * not-indexed path.
 */
public final class ArchitectureOverviewService {

    private final ArchitectureReadModel readModel = new ArchitectureReadModel();

    /**
     * Compose the bounded overview for {@code projectRoot}.
     *
     * @param projectRoot     the active project root; {@code null} → not-indexed envelope
     * @param graphStore      the injected snapshot store (same load path the read tools use)
     * @param manifestStore   the injected manifest store
     * @param clusterServiceSupplier supplies the active cluster service, or {@code null} when clustering is
     *                               opt-out/absent; evaluated lazily, only when a snapshot is present
     */
    public ArchitectureOverview overview(Path projectRoot, GraphSnapshotStore graphStore,
                                         IndexingManifestStore manifestStore,
                                         Supplier<ClusterSnapshotService> clusterServiceSupplier) {
        return overviewWithClusterState(projectRoot, graphStore, manifestStore,
                () -> new LoadedCluster(clusterServiceSupplier == null ? null : clusterServiceSupplier.get(),
                        "not-indexed", List.of()));
    }

    /** Preserves per-call cluster availability alongside the existing noncluster overview. */
    public ArchitectureOverview overviewWithClusterState(Path projectRoot, GraphSnapshotStore graphStore,
            IndexingManifestStore manifestStore, Supplier<LoadedCluster> clusterStateSupplier) {
        if (projectRoot == null || graphStore == null || manifestStore == null) {
            return readModel.overview(null, null, null);
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return readModel.overview(null, loadManifest(manifestStore, projectRoot), null);
        }
        GraphSnapshot snapshot;
        try {
            snapshot = graphStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return readModel.overview(null, loadManifest(manifestStore, projectRoot), null);
        }
        IndexingManifest manifest = loadManifest(manifestStore, projectRoot);
        LoadedCluster loaded = clusterStateSupplier == null ? null : clusterStateSupplier.get();
        return readModel.overview(snapshot, manifest, loaded == null ? null : loaded.service(),
                loaded == null ? List.of() : loaded.freshness());
    }

    private static IndexingManifest loadManifest(IndexingManifestStore manifestStore, Path projectRoot) {
        try {
            Optional<IndexingManifest> manifest =
                    manifestStore.load(IndexingCoordinator.manifestPath(projectRoot));
            return manifest.orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
