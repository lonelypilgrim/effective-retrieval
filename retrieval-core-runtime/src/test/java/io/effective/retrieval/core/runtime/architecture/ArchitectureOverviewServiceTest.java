package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 111 — the thin {@link ArchitectureOverviewService} facade resolves the active snapshot + manifest
 * (+ nullable cluster service) via the SAME stores the existing read tools use and delegates to
 * {@link ArchitectureReadModel}. An unbound project / missing snapshot returns the
 * {@code architecture.not_indexed} envelope without throwing (FR-010/FR-013). It does NOT re-implement
 * loading — it uses the injected {@link GraphSnapshotStore}/{@link IndexingManifestStore} (T014).
 */
class ArchitectureOverviewServiceTest {

    private final ArchitectureOverviewService service = new ArchitectureOverviewService();

    @Test
    void facadeLoadsActiveSnapshotAndManifestThenDelegatesToTheReadModel(@TempDir Path projectRoot)
            throws Exception {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:Ctrl", "java.class", "Ctrl",
                        io.effective.retrieval.core.api.model.ArchitecturalRole.CONTROLLER)
                .add("db.table:orders", "db.table", "orders", null)
                .link("java.class:Ctrl", "db.table:orders", "reads")
                .build();
        persist(projectRoot, snapshot, ArchitectureFixtures.manifest(2,
                Map.of("java.class", 1, "db.table", 1), Map.of("src/main/java", 2)));

        ArchitectureOverview overview = service.overview(projectRoot,
                new GraphSnapshotStore(), new IndexingManifestStore(), () -> null);

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        assertThat(overview.totals().artifactCount()).isEqualTo(2L);
        assertThat(overview.entrypoints().anchors()).extracting(a -> a.id())
                .containsExactly("java.class:Ctrl");
        assertThat(overview.persistence().anchors()).extracting(a -> a.id())
                .containsExactly("db.table:orders");
        assertThat(overview.clusters().note()).isEqualTo(ArchitectureOverview.CLUSTERING_NOT_INDEXED);
    }

    @Test
    void missingSnapshotYieldsNotIndexedEnvelopeWithoutThrowing(@TempDir Path projectRoot) {
        ArchitectureOverview overview = service.overview(projectRoot,
                new GraphSnapshotStore(), new IndexingManifestStore(), () -> null);

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
        assertThat(overview.totals().artifactCount()).isZero();
    }

    @Test
    void nullProjectRootYieldsNotIndexedEnvelope() {
        ArchitectureOverview overview = service.overview(null,
                new GraphSnapshotStore(), new IndexingManifestStore(), () -> null);
        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
    }

    @Test
    void clusterServiceSupplierIsForwardedToTheReadModel(@TempDir Path projectRoot) throws Exception {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .build();
        persist(projectRoot, snapshot, ArchitectureFixtures.manifest(1,
                Map.of("java.class", 1), Map.of()));
        Supplier<ClusterSnapshotService> supplier = () -> new io.effective.retrieval.core.runtime.cluster
                .FakeClusterSnapshotService(List.of(), List.of(), false,
                io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService.Mode.UNRESTRICTED);

        ArchitectureOverview overview = service.overview(projectRoot,
                new GraphSnapshotStore(), new IndexingManifestStore(), supplier);

        // A non-null (but empty) cluster service -> clusterCount 0 with NO clustering.not_indexed note.
        assertThat(overview.clusters().clusterCount()).isZero();
        assertThat(overview.clusters().note()).isNull();
    }

    @Test
    void corruptSnapshotFileYieldsNotIndexedEnvelopeWithoutThrowing(@TempDir Path projectRoot)
            throws Exception {
        Files.createDirectories(IndexingCoordinator.workspacePath(projectRoot));
        // A snapshot file that is not valid snapshot JSON → graphStore.load throws → not-indexed (no leak).
        Files.writeString(IndexingCoordinator.graphSnapshotPath(projectRoot), "{ not a snapshot");

        ArchitectureOverview overview = service.overview(projectRoot,
                new GraphSnapshotStore(), new IndexingManifestStore(), () -> null);

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
    }

    @Test
    void missingStoresYieldNotIndexedEnvelope(@TempDir Path projectRoot) {
        assertThat(service.overview(projectRoot, null, new IndexingManifestStore(), () -> null).status())
                .isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
        assertThat(service.overview(projectRoot, new GraphSnapshotStore(), null, () -> null).status())
                .isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
    }

    @Test
    void manifestSourcedTotalsSurviveTheLoadRoundTrip(@TempDir Path projectRoot) throws Exception {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .add("db.table:t", "db.table", "t", null)
                .add("java.class:B", "java.class", "B", null)
                .link("java.class:A", "java.class:B", "calls")
                .build();
        persist(projectRoot, snapshot, ArchitectureFixtures.manifest(3,
                Map.of("java.class", 2, "db.table", 1), Map.of("src/main/java", 3)));

        ArchitectureOverview overview = service.overview(projectRoot,
                new GraphSnapshotStore(), new IndexingManifestStore(), () -> null);

        assertThat(overview.totals().artifactCount()).isEqualTo(3L);
        assertThat(overview.totals().graphLinkCount()).isEqualTo(1L);
        assertThat(overview.totals().distinctKinds()).isEqualTo(2);
        assertThat(overview.roots().originCounts()).containsEntry("src/main/java", 3);
        assertThat(overview.generation().generationId()).isEqualTo(ArchitectureFixtures.GEN);
    }

    private static void persist(Path projectRoot, GraphSnapshot snapshot, IndexingManifest manifest)
            throws Exception {
        Files.createDirectories(IndexingCoordinator.workspacePath(projectRoot));
        new GraphSnapshotStore().save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot), manifest);
    }
}
