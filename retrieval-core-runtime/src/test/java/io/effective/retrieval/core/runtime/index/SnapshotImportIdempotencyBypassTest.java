package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T014: T-C1 / FR-013 — loadStoredIndex at G1 (caches G1) → --overwrite import to G2 →
 * a fresh service reports FRESH at G2, NOT cached G1.
 *
 * <p>This tests the store-level import write; the coordinator-level forced-reload (bypassing the
 * :250-258 idempotency guard in an EXISTING service instance) is tested in RetrievalServiceSnapshotTest.
 */
class SnapshotImportIdempotencyBypassTest {

    @TempDir
    Path project1Root; // the "G1" index source project

    @TempDir
    Path project2Root; // the "G2" index source project

    @TempDir
    Path targetProject; // where we import into

    @TempDir
    Path bundleDir;

    @Test
    void overwriteImportToG2ServesFreshAtG2() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));

        // Build G1 index
        writeSource(project1Root, "app1");
        RetrievalService svc1 = factory.create(project1Root);
        RetrievalStatus g1Status = svc1.indexProject(project1Root);
        String g1 = g1Status.artifactGenerationId();

        // Export G1 bundle
        Path bundle1 = bundleDir.resolve("g1.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(project1Root), bundle1, "ph1");

        // Import G1 into target
        new SnapshotBundleStore().importInto(bundle1, IndexingCoordinator.workspacePath(targetProject), false);

        // Create a target service and load G1 (this caches G1 in the service's in-memory Lucene gen)
        RetrievalService targetService = factory.create(targetProject);
        RetrievalStatus loaded1 = targetService.loadStoredIndex(targetProject);
        assertThat(loaded1.freshness()).isEqualTo("FRESH");
        assertThat(loaded1.artifactGenerationId()).isEqualTo(g1);

        // Build G2 index (different source project → different generationId)
        writeSource(project2Root, "app2");
        RetrievalService svc2 = factory.create(project2Root);
        RetrievalStatus g2Status = svc2.indexProject(project2Root);
        String g2 = g2Status.artifactGenerationId();
        assertThat(g2).isNotEqualTo(g1);

        // Export G2 bundle
        Path bundle2 = bundleDir.resolve("g2.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(project2Root), bundle2, "ph2");

        // Import G2 into target WITH overwrite — store-level swaps the workspace to G2
        new SnapshotBundleStore().importInto(bundle2, IndexingCoordinator.workspacePath(targetProject), true);

        // A FRESH service at targetProject sees G2 (workspace-on-disk is at G2)
        RetrievalService freshTargetService = factory.create(targetProject);
        RetrievalStatus loadedAfterImport = freshTargetService.loadStoredIndex(targetProject);
        assertThat(loadedAfterImport.freshness()).isEqualTo("FRESH");
        assertThat(loadedAfterImport.artifactGenerationId()).isEqualTo(g2);
    }

    private void writeSource(Path project, String artifactId) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>"
                + artifactId + "</artifactId><version>1.0</version></project>");
    }
}
