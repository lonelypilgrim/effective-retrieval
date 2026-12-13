package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 502 (D1, FR-001, FR-003): {@link IndexingCoordinator#indexRun} hands out the snapshot the run
 * built and saved, and hands out NONE on every route that built no snapshot. Those routes are the NOOP
 * short-circuit, the shrink refusal and the busy rejection. On those routes the summary must take the disk
 * path, as today.
 */
class IndexingCoordinatorIndexRunTest {

    /** 24 types: 23 {@code calls} along the sorted chain plus 7 {@code uses} (every third). */
    private static final long FIXTURE_LINKS = 30;

    @TempDir
    Path root;

    private static IndexingCoordinator.IndexRun run(Fixture502 fixture, boolean force) {
        try (var owner = new IndexWriterLock().tryAcquireForIndex(fixture.root).orElseThrow()) {
            return fixture.coordinator.indexRun(fixture.root, force, owner);
        }
    }

    private static boolean has(IndexingManifest manifest, String code) {
        return manifest.diagnostics().stream().map(Diagnostic::code).anyMatch(code::equals);
    }

    @Test
    void aFreshRunHandsOverTheVerySnapshotItSaved() throws Exception {
        Fixture502 fixture = new Fixture502(root);

        IndexingCoordinator.IndexRun run = run(fixture, true);

        GraphSnapshot saved = fixture.coordinatorStore.takeLastSaved();
        assertThat(run.snapshot()).as("the in-memory snapshot is the instance that was saved").isSameAs(saved);
        GraphSnapshot onDisk = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        assertThat(run.snapshot().linkCount()).isEqualTo(onDisk.linkCount()).isEqualTo(FIXTURE_LINKS);
        assertThat(run.snapshot().artifactCount()).isEqualTo(onDisk.artifactCount()).isEqualTo(24);
        assertThat(run.snapshot().graphGenerationId()).isEqualTo(onDisk.graphGenerationId())
                .isEqualTo(run.manifest().generationId());
        assertThat(run.snapshot().artifactGenerationId()).isEqualTo(onDisk.artifactGenerationId());
        assertThat(fixture.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow())
                .as("the handed-out manifest is the one persisted")
                .isEqualTo(run.manifest());
    }

    @Test
    void theNoopShortCircuitHandsOverNoSnapshot() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        IndexingCoordinator.IndexRun first = run(fixture, true);

        IndexingCoordinator.IndexRun noop = run(fixture, false);

        assertThat(has(noop.manifest(), IndexDiagnosticCodes.INCREMENTAL_NOOP)).isTrue();
        assertThat(noop.manifest().generationId()).isEqualTo(first.manifest().generationId());
        assertThat(noop.snapshot()).as("NOOP builds no canonical graph, so it hands over none").isNull();
    }

    @Test
    void aShrinkRefusalHandsOverNoSnapshot() throws Exception {
        Fixture502 fixture = Fixture502.wholeProject(root);
        run(fixture, true);
        fixture.shrink();
        fixture.touch(Fixture502.NAMES.get(0));

        IndexingCoordinator.IndexRun refused = run(fixture, false);

        assertThat(has(refused.manifest(), IndexDiagnosticCodes.SHRINK_REFUSED)).isTrue();
        assertThat(refused.snapshot()).isNull();
    }

    @Test
    void aBusyRejectionHandsOverNoSnapshotAndTheParkedRunStillHandsOverItsOwn() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        try (var owner = new IndexWriterLock().tryAcquireForIndex(root).orElseThrow()) {
            CountDownLatch parked = fixture.coordinatorStore.parkNextSave();
            CompletableFuture<IndexingCoordinator.IndexRun> first =
                    CompletableFuture.supplyAsync(() -> fixture.coordinator.indexRun(root, true, owner));
            assertThat(parked.await(60, TimeUnit.SECONDS)).as("the first run reached its snapshot save").isTrue();

            // The caller already holds the writer handle, so only the in-flight flag can reject this call.
            IndexingCoordinator.IndexRun second = fixture.coordinator.indexRun(root, true, owner);

            assertThat(has(second.manifest(), "index.concurrent_call")).isTrue();
            assertThat(second.snapshot()).isNull();
            fixture.coordinatorStore.releaseSave();
            IndexingCoordinator.IndexRun completed = first.get(60, TimeUnit.SECONDS);
            assertThat(completed.snapshot()).isNotNull();
            assertThat(completed.snapshot().linkCount()).isEqualTo(FIXTURE_LINKS);
        }
    }
}
