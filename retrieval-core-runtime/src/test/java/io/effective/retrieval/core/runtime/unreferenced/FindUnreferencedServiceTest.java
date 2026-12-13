package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 191 — the service resolution layer (one pinned on-disk snapshot + manifest active-plugin
 * derivation): unbound/missing/unreadable snapshot → the honest not-indexed envelope (FR-018, never an
 * empty success); manifest {@code activePlugins} feeds provenance (IMP-3); an OLDER manifest without
 * {@code activePlugins} falls back to the pluginStatuses ids (the ManifestValidationSummaryMapper
 * precedent); a missing manifest degrades to an empty active set (clean-negative fires honestly).
 */
class FindUnreferencedServiceTest {

    @TempDir
    Path projectRoot;

    private final FindUnreferencedService service = new FindUnreferencedService();
    private static final FindUnreferencedRequest NO_TEST_REQUEST =
            new FindUnreferencedRequest("no_test", null, null, null, null, null, null, null);

    private void writeSnapshot() {
        List<Artifact> artifacts = List.of(
                UnreferencedFixtures.artifact("java.method:com.acme.A#m()", "java.method", "m",
                        "root", "src/A.java"));
        GraphSnapshotStore store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                store.build(UnreferencedFixtures.GEN, UnreferencedFixtures.GRAPH_GEN, artifacts,
                        List.<Link>of()));
    }

    private void writeManifest(List<String> activePlugins, List<PluginStatus> statuses) {
        IndexingManifest manifest = new IndexingManifest(UnreferencedFixtures.GEN, 1,
                Map.of("java.method", 1), statuses, List.of(), List.of(),
                "2026-06-10T00:00:00Z", Map.of(), Map.of(), 0, Map.of(), activePlugins, 0L);
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot), manifest);
    }

    @Test
    void nullProjectRootIsTheHonestNotIndexedEnvelope() {
        FindUnreferencedResult result = service.find(null, NO_TEST_REQUEST, new GraphSnapshotStore(),
                new IndexingManifestStore(), UnreferencedFixtures.registry(), "FRESH",
                EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
        assertThat(result.diagnostics()).singleElement().satisfies(d ->
                assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.NOT_INDEXED));
    }

    @Test
    void missingOnDiskSnapshotIsNotIndexedNeverAnEmptySuccess() {
        FindUnreferencedResult result = service.find(projectRoot, NO_TEST_REQUEST,
                new GraphSnapshotStore(), new IndexingManifestStore(),
                UnreferencedFixtures.registry(), "FRESH", EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
        assertThat(result.totalMatched()).isZero();
    }

    @Test
    void corruptSnapshotFileDegradesToNotIndexedNotAThrow() throws Exception {
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        Files.createDirectories(snapshotPath.getParent());
        Files.writeString(snapshotPath, "{not-a-snapshot");

        FindUnreferencedResult result = service.find(projectRoot, NO_TEST_REQUEST,
                new GraphSnapshotStore(), new IndexingManifestStore(),
                UnreferencedFixtures.registry(), "FRESH", EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
    }

    @Test
    void manifestActivePluginsFeedTheProvenanceIntersection() {
        writeSnapshot();
        writeManifest(List.of("java-source", "tests-junit"), List.of());

        FindUnreferencedResult result = service.find(projectRoot, NO_TEST_REQUEST,
                new GraphSnapshotStore(), new IndexingManifestStore(),
                UnreferencedFixtures.registry(), "FRESH", EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.provenance().activePlugins()).containsExactly("java-source", "tests-junit");
        assertThat(result.cleanNegative()).isFalse();
    }

    @Test
    void olderManifestWithoutActivePluginsFallsBackToPluginStatusIds() {
        writeSnapshot();
        writeManifest(List.of(), List.of(
                new PluginStatus("tests-junit", "0.1.0",
                        io.effective.retrieval.core.runtime.index.PluginRunStatus.COMPLETED,
                        1, 0, List.of(), List.of()),
                new PluginStatus("java-source", "0.1.0",
                        io.effective.retrieval.core.runtime.index.PluginRunStatus.COMPLETED,
                        1, 0, List.of(), List.of())));

        FindUnreferencedResult result = service.find(projectRoot, NO_TEST_REQUEST,
                new GraphSnapshotStore(), new IndexingManifestStore(),
                UnreferencedFixtures.registry(), "FRESH", EntrypointKindRegistry.empty());

        assertThat(result.provenance().activePlugins()).containsExactly("java-source", "tests-junit");
        assertThat(result.cleanNegative()).isFalse();
    }

    @Test
    void missingManifestDegradesToAnEmptyActiveSetAndFiresCleanNegative() {
        writeSnapshot(); // snapshot exists, manifest does not.

        FindUnreferencedResult result = service.find(projectRoot, NO_TEST_REQUEST,
                new GraphSnapshotStore(), new IndexingManifestStore(),
                UnreferencedFixtures.registry(), "FRESH", EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.provenance().activePlugins()).isEmpty();
        assertThat(result.cleanNegative()).isTrue(); // honest: no provable test-evidence producer.
    }

    @Test
    void nullRegistryYieldsEmptyProvenanceAndStillScansHonestly() {
        // An unwired service (no withEdgeTypeRegistry) must not throw: owners unknown → empty
        // provenance + clean-negative (absence claims without a registry are vacuous).
        writeSnapshot();
        writeManifest(List.of("java-source", "tests-junit"), List.of());

        FindUnreferencedResult result = service.find(projectRoot, NO_TEST_REQUEST,
                new GraphSnapshotStore(), new IndexingManifestStore(), null, "FRESH",
                EntrypointKindRegistry.empty());

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.totalMatched()).isEqualTo(1);
        assertThat(result.provenance().activePlugins()).isEmpty();
        assertThat(result.cleanNegative()).isTrue();
    }
}
