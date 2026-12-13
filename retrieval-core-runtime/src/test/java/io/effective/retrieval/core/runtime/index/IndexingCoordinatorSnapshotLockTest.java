package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T022: FR-016 — an import or export attempted while indexingInProgress is held →
 * index.concurrent_call ERROR, NO partial work; lock released in finally; sequential succeeds.
 */
class IndexingCoordinatorSnapshotLockTest {

    @TempDir
    Path projectRoot;

    @TempDir
    Path bundleDir;

    @TempDir
    Path targetProject;

    @Test
    void exportWhileIndexingInProgress_yieldsConcurrentCallError() throws Exception {
        buildIndex(projectRoot);
        Path bundle = bundleDir.resolve("snap.bundle");

        CountDownLatch indexStarted = new CountDownLatch(1);
        CountDownLatch indexHold = new CountDownLatch(1);
        IndexingCoordinator coordinator = buildBlockingCoordinator(indexStarted, indexHold);

        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<IndexingManifest> indexFuture = exec.submit(() -> coordinator.index(projectRoot));
            assertThat(indexStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // Try export while index is running (lock held)
            RetrievalStatus exportResult = coordinator.exportSnapshot(
                    IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");
            assertThat(exportResult.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.concurrent_call");
            assertThat(exportResult.diagnostics()).filteredOn(d -> "index.concurrent_call".equals(d.code()))
                    .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR));

            // Bundle must NOT have been written
            assertThat(bundle).doesNotExist();

            indexHold.countDown();
            indexFuture.get(10, TimeUnit.SECONDS);
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void importWhileIndexingInProgress_yieldsConcurrentCallError() throws Exception {
        buildIndex(projectRoot);
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");

        CountDownLatch indexStarted = new CountDownLatch(1);
        CountDownLatch indexHold = new CountDownLatch(1);
        IndexingCoordinator coordinator = buildBlockingCoordinator(indexStarted, indexHold);

        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<IndexingManifest> indexFuture = exec.submit(() -> coordinator.index(projectRoot));
            assertThat(indexStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // Try import while index is running (lock held)
            RetrievalStatus importResult = coordinator.importSnapshot(bundle,
                    IndexingCoordinator.workspacePath(targetProject), false);
            assertThat(importResult.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.concurrent_call");

            // Target workspace must be unchanged (nothing imported)
            assertThat(IndexingCoordinator.manifestPath(targetProject)).doesNotExist();

            indexHold.countDown();
            indexFuture.get(10, TimeUnit.SECONDS);
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void sequentialExportAndImportSucceedWithCoordinator() throws Exception {
        buildIndex(projectRoot);
        IndexingCoordinator coordinator = buildCoordinator();

        Path bundle = bundleDir.resolve("snap.bundle");
        RetrievalStatus exportResult = coordinator.exportSnapshot(
                IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");
        assertThat(exportResult.diagnostics()).filteredOn(d -> d.severity() == DiagnosticSeverity.ERROR).isEmpty();
        assertThat(bundle).exists();

        RetrievalStatus importResult = coordinator.importSnapshot(bundle,
                IndexingCoordinator.workspacePath(targetProject), false);
        assertThat(importResult.diagnostics()).filteredOn(d -> d.severity() == DiagnosticSeverity.ERROR).isEmpty();
        assertThat(IndexingCoordinator.manifestPath(targetProject)).exists();
    }

    @Test
    void postImportActionRunsInsideLock_concurrentIndexCannotInterleave_F5() throws Exception {
        // F-5: prove that postImportAction runs while indexingInProgress is still held,
        // so a concurrent index() cannot interleave between the promote and the reload.
        buildIndex(projectRoot);
        IndexingCoordinator coordinator = buildCoordinator();

        Path bundle = bundleDir.resolve("snap-f5.bundle");
        coordinator.exportSnapshot(IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");

        // The postImportAction will attempt coordinator.index() from another thread.
        // If the lock is properly held, that attempt must yield index.concurrent_call.
        java.util.concurrent.atomic.AtomicReference<IndexingManifest> concurrentResult =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.CountDownLatch actionStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch actionDone = new java.util.concurrent.CountDownLatch(1);

        Runnable postImportAction = () -> {
            actionStarted.countDown();
            // Attempt a concurrent index while the import lock is held
            ExecutorService exec = Executors.newSingleThreadExecutor();
            try {
                Future<IndexingManifest> future = exec.submit(() -> coordinator.index(targetProject));
                IndexingManifest manifest = future.get(5, TimeUnit.SECONDS);
                concurrentResult.set(manifest);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                exec.shutdownNow();
                actionDone.countDown();
            }
        };

        RetrievalStatus importStatus = coordinator.importSnapshot(bundle,
                IndexingCoordinator.workspacePath(targetProject), false, null, postImportAction);

        assertThat(actionDone.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(importStatus.freshness()).isNotEqualTo("FAILED");

        // The concurrent index() attempt made inside postImportAction (while lock was held)
        // must have been rejected with index.concurrent_call
        IndexingManifest concurrent = concurrentResult.get();
        assertThat(concurrent).isNotNull();
        assertThat(concurrent.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains("index.concurrent_call");
    }

    @Test
    void lockIsReleasedAfterExportAllowingSubsequentExport() throws Exception {
        buildIndex(projectRoot);
        IndexingCoordinator coordinator = buildCoordinator();

        Path bundle1 = bundleDir.resolve("snap1.bundle");
        coordinator.exportSnapshot(IndexingCoordinator.workspacePath(projectRoot), bundle1, "ph");

        // Lock must be released — can export again
        Path bundle2 = bundleDir.resolve("snap2.bundle");
        RetrievalStatus second = coordinator.exportSnapshot(
                IndexingCoordinator.workspacePath(projectRoot), bundle2, "ph");
        assertThat(second.diagnostics()).filteredOn(d -> "index.concurrent_call".equals(d.code())).isEmpty();
        assertThat(bundle2).exists();
    }

    // --- helpers ---

    private void buildIndex(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project).indexProject(project);
    }

    private IndexingCoordinator buildCoordinator() {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of());
    }

    private IndexingCoordinator buildBlockingCoordinator(CountDownLatch started, CountDownLatch hold) {
        // Use a plugin that blocks inside extraction to hold the indexingInProgress lock
        RetrievalPlugin blockingPlugin = new SnapshotTestFixtures.MinimalPlugin() {
            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> {
                    started.countDown();
                    try {
                        hold.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of();
                });
            }
        };
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(blockingPlugin));
    }
}
