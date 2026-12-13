package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T015: T-C2 / FR-014 — crash-simulation test. Simulates a crash after each promote step
 * and asserts the partial-state matrix classification (never falsely FRESH).
 *
 * <p>The promote order is: Lucene → graph → manifest LAST.
 */
class SnapshotImportCrashMatrixTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    private final RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
            List.of(new SnapshotTestFixtures.MinimalPlugin()));

    @Test
    void crashBeforeAnyPromote_priorWorkspaceIntact() throws Exception {
        buildIndexAt(sourceProject);
        buildIndexAt(targetProject);
        RetrievalService targetSvc = factory.create(targetProject);
        String g1 = targetSvc.loadStoredIndex(targetProject).artifactGenerationId();

        // Build a bundle from source
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // Simulate crash before any promote: create a temp dir inside the workspace, don't promote
        Path workspace = IndexingCoordinator.workspacePath(targetProject);
        Path tmpDir = workspace.resolve("import-tmp-crash-sim");
        Files.createDirectories(tmpDir);

        // Target workspace must still be intact (FRESH at G1)
        RetrievalService freshSvc = factory.create(targetProject);
        RetrievalStatus status = freshSvc.loadStoredIndex(targetProject);
        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.artifactGenerationId()).isEqualTo(g1);

        // Cleanup
        deleteRecursive(tmpDir);
    }

    @Test
    void crashAfterLuceneOnly_notFreshState() throws Exception {
        buildIndexAt(sourceProject);
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        buildIndexAt(targetProject);

        Path srcWorkspace = IndexingCoordinator.workspacePath(sourceProject);
        Path tgtWorkspace = IndexingCoordinator.workspacePath(targetProject);

        // Replace Lucene directory with source's Lucene (different generation)
        Path srcLucene = srcWorkspace.resolve("lucene").resolve("artifacts");
        Path tgtLucene = tgtWorkspace.resolve("lucene").resolve("artifacts");
        deleteRecursive(tgtLucene);
        copyRecursive(srcLucene, tgtLucene);

        // Now: Lucene is at source gen, but manifest and graph still at target gen (G1)
        RetrievalService svc = factory.create(targetProject);
        RetrievalStatus status = svc.loadStoredIndex(targetProject);

        // Must NOT be falsely FRESH — should be PARTIAL, STALE, or INCOMPATIBLE
        assertThat(status.freshness()).isNotEqualTo("FRESH");
        assertThat(status.freshness()).isIn("PARTIAL", "STALE", "INCOMPATIBLE");
    }

    @Test
    void crashAfterLuceneAndGraph_beforeManifest_staleOrPartial() throws Exception {
        buildIndexAt(sourceProject);
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        buildIndexAt(targetProject);

        Path srcWorkspace = IndexingCoordinator.workspacePath(sourceProject);
        Path tgtWorkspace = IndexingCoordinator.workspacePath(targetProject);

        // Lucene swapped
        Path srcLucene = srcWorkspace.resolve("lucene").resolve("artifacts");
        Path tgtLucene = tgtWorkspace.resolve("lucene").resolve("artifacts");
        deleteRecursive(tgtLucene);
        copyRecursive(srcLucene, tgtLucene);

        // Graph swapped
        Files.copy(IndexingCoordinator.graphSnapshotPath(sourceProject),
                IndexingCoordinator.graphSnapshotPath(targetProject),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        // Manifest NOT swapped (old generation)
        // Result: Lucene+graph at source gen, manifest at old target gen
        RetrievalService svc = factory.create(targetProject);
        RetrievalStatus status = svc.loadStoredIndex(targetProject);

        // Must NOT be falsely FRESH
        assertThat(status.freshness()).isNotEqualTo("FRESH");
        assertThat(status.freshness()).isIn("PARTIAL", "STALE");
        assertThat(status.diagnostics()).extracting("code")
                .anyMatch(c -> "retrieval.stale_generation".equals(c) || "index.partial_index".equals(c)
                        || "chain.generation_drift".equals(c) || "index.publication_incomplete".equals(c));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ABSENT", "ACTIVE", "INVALIDATING"})
    void completePromoteYieldsFreshCoreAndTrueClusterAbsence(String priorClusterMode) throws Exception {
        buildIndexAt(sourceProject);
        String incoming = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(sourceProject))
                .orElseThrow().generationId();
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");
        Path workspace = IndexingCoordinator.workspacePath(targetProject);
        boolean overwrite = !priorClusterMode.equals("ABSENT");
        if (overwrite) {
            buildIndexAt(targetProject);
            String prior = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(targetProject))
                    .orElseThrow().generationId();
            SnapshotBundleTestFixtures.writeClusterState(workspace, prior, priorClusterMode);
        }

        assertThat(new SnapshotBundleStore().importInto(bundle, workspace, overwrite)).isEmpty();

        RetrievalService svc = factory.create(targetProject);
        try {
            RetrievalStatus status = svc.loadStoredIndex(targetProject);
            assertThat(status.freshness()).isEqualTo("FRESH");
            assertThat(status.artifactGenerationId()).isEqualTo(incoming);
            assertThat(status.graphGenerationId()).isEqualTo(incoming);
            assertThat(workspace.resolve("cluster-state")).doesNotExist();
            assertThat(workspace.resolve("cluster-snapshot.json")).doesNotExist();
            assertThat(workspace.resolve("cluster-lineage.json")).doesNotExist();
            assertThat(svc.listClusters(ListClustersRequest.defaults()).diagnostics())
                    .extracting(Diagnostic::code).containsExactly("clustering.not_indexed");
        } finally {
            svc.release();
        }
    }

    @Test
    void siblingTempDirCleanedUpAfterSuccessfulImport() throws Exception {
        buildIndexAt(sourceProject);
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // After successful import, no orphaned tmp dirs remain
        new SnapshotBundleStore().importInto(bundle, IndexingCoordinator.workspacePath(targetProject), false);

        Path workspace = IndexingCoordinator.workspacePath(targetProject);
        try (Stream<Path> dirs = Files.list(workspace)) {
            long orphanedTmps = dirs.filter(p -> p.getFileName().toString().startsWith("import-tmp-")).count();
            assertThat(orphanedTmps).isZero();
        }
    }

    @Test
    void orphanedTmpDirFromPriorCrashIsCleanedUpOnNextImport() throws Exception {
        buildIndexAt(sourceProject);
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // Create a fake orphaned tmp dir in the workspace
        Path workspace = IndexingCoordinator.workspacePath(targetProject);
        Files.createDirectories(workspace);
        Path orphaned = workspace.resolve("import-tmp-deadbeef");
        Files.createDirectories(orphaned);
        Files.writeString(orphaned.resolve("orphan.txt"), "I am orphaned");

        // Now run import — should clean up orphaned tmp
        new SnapshotBundleStore().importInto(bundle, IndexingCoordinator.workspacePath(targetProject), false);

        assertThat(orphaned).doesNotExist();
    }

    // --- helpers ---

    private void buildIndexAt(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        RetrievalService service = factory.create(project);
        try {
            service.indexProject(project);
        } finally {
            service.release();
        }
    }

    private static void deleteRecursive(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {}
            });
        }
    }

    private static void copyRecursive(Path src, Path dest) throws IOException {
        Files.createDirectories(dest);
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path target = dest.resolve(src.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
