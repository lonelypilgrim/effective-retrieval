package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 248 (US1): {@code AsyncIndexingCoordinator.status} auto-recovers a persisted STALE_LOCK /
 * dead-RUNNING record to a STICKY recovered REUSED carrying the manifest generation + a WARN
 * {@code index.stale_lock_recovered}, gated on a FRESH manifest probe AND a free writer lock. Mirrors the
 * arrange/act/assert shape of {@link AsyncIndexingCoordinatorTest} (TQ-002), with EXACT assertions on the
 * recovered state/generation/diagnostic code+severity (TQ-003). Contract IDs: C1, C2, C3, C4, C6a, C6b, C12.
 */
class AsyncIndexingCoordinatorStaleLockRecoveryTest {
    @TempDir
    Path tempDir;

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-05-24T10:15:30Z"), ZoneOffset.UTC);
    private static final String PRIOR_GEN = "gen-prior";
    private static final String RECOVERED_GEN = "gen-recovered";

    /** C1: persisted STALE_LOCK + FRESH probe + free lock → REUSED(manifest gen) + recovery WARN. */
    @Test
    void persistedStaleLockWithFreshManifestRecoversToReusedWithRecoveryWarn() {
        Path root = tempDir.resolve("c1-recover");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        store.save(root, staleLock(root));
        AsyncIndexingCoordinator coordinator = coordinator(store, freshProbe(RECOVERED_GEN));

        AsyncIndexJobState state = coordinator.status(root);

        assertThat(state.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(state.artifactGenerationId()).isEqualTo(RECOVERED_GEN);
        assertThat(state.graphGenerationId()).isEqualTo(RECOVERED_GEN);
        assertThat(state.diagnostics()).extracting(Diagnostic::code).containsExactly("index.stale_lock_recovered");
        assertThat(state.diagnostics()).extracting(Diagnostic::severity).containsExactly(DiagnosticSeverity.WARN);
        assertThat(state.diagnostics().get(0).generationId()).isEqualTo(RECOVERED_GEN);
        coordinator.close();
    }

    /** C2: after C1 recovery the persisted record is REUSED(manifest gen); a second poll is sticky (no re-derive). */
    @Test
    void recoveryIsStickyAndDoesNotReProbeOnSecondPoll() {
        Path root = tempDir.resolve("c2-sticky");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        store.save(root, staleLock(root));
        AtomicInteger probeCalls = new AtomicInteger();
        ManifestFreshnessProbe countingProbe = r -> {
            probeCalls.incrementAndGet();
            return Optional.of(RECOVERED_GEN);
        };
        AsyncIndexingCoordinator coordinator = coordinator(store, countingProbe);

        AsyncIndexJobState first = coordinator.status(root);
        assertThat(first.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(probeCalls.get()).isEqualTo(1);

        // The persisted record is now terminal REUSED with the recovered generation.
        AsyncIndexJobState persisted = store.load(root).orElseThrow();
        assertThat(persisted.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(persisted.artifactGenerationId()).isEqualTo(RECOVERED_GEN);

        // A second poll returns the recovered REUSED verbatim WITHOUT re-probing the manifest.
        AsyncIndexJobState second = coordinator.status(root);
        assertThat(second.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(second.artifactGenerationId()).isEqualTo(RECOVERED_GEN);
        assertThat(probeCalls.get()).isEqualTo(1);
        coordinator.close();
    }

    /** C3: persisted dead-RUNNING (no live job) + FRESH probe + free lock → recovers to REUSED (no transient STALE_LOCK). */
    @Test
    void deadRunningWithFreshManifestRecoversToReusedDirectly() {
        Path root = tempDir.resolve("c3-dead-running");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        store.save(root, deadRunning(root));
        AsyncIndexingCoordinator coordinator = coordinator(store, freshProbe(RECOVERED_GEN));

        AsyncIndexJobState state = coordinator.status(root);

        assertThat(state.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(state.artifactGenerationId()).isEqualTo(RECOVERED_GEN);
        assertThat(state.graphGenerationId()).isEqualTo(RECOVERED_GEN);
        assertThat(state.diagnostics()).extracting(Diagnostic::code).containsExactly("index.stale_lock_recovered");
        coordinator.close();
    }

    @Test
    void verifiesDeadJobPublicationWhileHoldingTheWriterLock() {
        Path root = tempDir.resolve("recovery-race");
        var store = new AsyncIndexJobStore();
        store.save(root, deadRunning(root));
        var competitor = new IndexWriterLock();
        ManifestFreshnessProbe probe = project -> {
            var competingWriter = competitor.tryAcquire(project);
            competingWriter.ifPresent(IndexWriterLock.LockHandle::close);
            assertThat(competingWriter).as("publication cannot advance between verification and recovery").isEmpty();
            return Optional.of(RECOVERED_GEN);
        };
        try (var coordinator = coordinator(store, probe)) {
            assertThat(coordinator.status(root).artifactGenerationId()).isEqualTo(RECOVERED_GEN);
            assertThat(store.load(root).orElseThrow().state()).isEqualTo(AsyncIndexState.REUSED);
        }
    }

    @Test
    void deadJobWithPendingWriteCannotRecoverButLostAcknowledgementCan() throws Exception {
        Path root = tempDir.resolve("interrupted-writer");
        var store = new AsyncIndexJobStore();
        try (var fixture = new GenerationFixture(root);
                var coordinator = coordinator(store, ManifestFreshnessProbe.manifestBacked())) {
            String original = fixture.coordinator.index(root).generationId();
            store.save(root, deadRunning(root));
            GenerationPublication.begin(fixture.workspace(), "incomplete-candidate", original);
            assertThat(coordinator.status(root).state()).isEqualTo(AsyncIndexState.STALE_LOCK);

            fixture.editAlpha("completedBeforeAcknowledgement");
            String completed = fixture.coordinator.index(root).generationId();
            assertThat(completed).isNotEqualTo(original);
            store.save(root, deadRunning(root));
            var recovered = coordinator.status(root);
            assertThat(recovered.state()).isEqualTo(AsyncIndexState.REUSED);
            assertThat(recovered.artifactGenerationId()).isEqualTo(completed);
            assertThat(recovered.graphGenerationId()).isEqualTo(completed);
            assertThat(recovered.diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("index.stale_lock_recovered");
        }
    }

    @Test
    void recoveryDoesNotOverwriteANewerJobThatFinishedBeforeLockAcquisition() {
        Path root = tempDir.resolve("lost-update");
        var underlying = new AsyncIndexJobStore();
        var prior = deadRunning(root);
        var replacement = new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174090",
                root.toString(), AsyncIndexState.SUCCEEDED, FIXED_CLOCK.instant(), FIXED_CLOCK.instant(),
                FIXED_CLOCK.instant(), RECOVERED_GEN, RECOVERED_GEN, null, 0, List.of(), null);
        underlying.save(root, prior);
        var swap = new java.util.concurrent.atomic.AtomicBoolean(true);
        var store = new AsyncIndexJobStore() {
            @Override
            public Optional<AsyncIndexJobState> load(Path project) {
                var original = underlying.load(project);
                if (swap.getAndSet(false)) {
                    try (var competingWriter = new IndexWriterLock().tryAcquire(root).orElseThrow()) {
                        underlying.save(root, replacement);
                    }
                }
                return original;
            }
        };
        try (var coordinator = coordinator(store, freshProbe(RECOVERED_GEN))) {
            assertThat(coordinator.status(root)).isEqualTo(replacement);
            assertThat(underlying.load(root)).contains(replacement);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void deadJobNeedsPublicationEvidenceAfterItsStart(boolean completedNoOp) throws Exception {
        Path root = tempDir.resolve("job-start");
        var store = new AsyncIndexJobStore() {
            @Override
            public void save(Path project, AsyncIndexJobState state) {
                super.save(project, state);
                if (state.state() == AsyncIndexState.RUNNING) {
                    throw new IllegalStateException("process stopped immediately after saving RUNNING");
                }
            }
        };
        try (var fixture = new GenerationFixture(root)) {
            var initial = fixture.coordinator.index(root);
            if (!completedNoOp) {
                fixture.editAlpha("neverExtracted");
            }
            try (var interrupted = coordinator(store, ManifestFreshnessProbe.manifestBacked())) {
                org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                        () -> interrupted.submit(root, false, 0));
            }
            assertThat(store.load(root).orElseThrow().state()).isEqualTo(AsyncIndexState.RUNNING);
            if (completedNoOp) {
                var checked = fixture.coordinator.index(root);
                assertThat(checked.generationId()).isEqualTo(initial.generationId());
                assertThat(checked.diagnostics()).extracting(Diagnostic::code).contains("index.incremental_noop");
            }
            try (var restarted = coordinator(store, ManifestFreshnessProbe.manifestBacked())) {
                var result = restarted.status(root);
                assertThat(result.state()).isEqualTo(completedNoOp ? AsyncIndexState.REUSED : AsyncIndexState.STALE_LOCK);
                if (!completedNoOp) {
                    assertThat(restarted.status(root).state()).isEqualTo(AsyncIndexState.STALE_LOCK);
                }
            }
        }
    }

    @Test
    void capacityQueueCannotOverwriteTheJobRecordOfARootLockedForRecovery() throws Exception {
        Path locked = tempDir.resolve("recovering");
        Path busy = tempDir.resolve("busy");
        var store = new AsyncIndexJobStore();
        store.save(locked, deadRunning(locked));
        var probeEntered = new java.util.concurrent.CountDownLatch(1);
        var finishProbe = new java.util.concurrent.CountDownLatch(1);
        var finishBusy = new java.util.concurrent.CountDownLatch(1);
        try (var recovery = coordinator(store, root -> {
                    probeEntered.countDown();
                    await(finishProbe);
                    return Optional.of(RECOVERED_GEN);
                });
                var other = new AsyncIndexingCoordinator(store, new IndexWriterLock(), (root, force) -> {
                    await(finishBusy);
                    return new AsyncIndexingCoordinator.IndexResult("busy", "busy", List.of(), null);
                }, FIXED_CLOCK, 1);
                var thread = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var result = thread.submit(() -> recovery.status(locked));
            try {
                await(probeEntered);
                other.submit(busy, true, 0);
                var request = other.submit(locked, true, 0);
                assertThat(request.state()).isEqualTo(AsyncIndexState.RUNNING);
                assertThat(request.jobId()).isNull();
                assertThat(store.load(locked).orElseThrow().jobId()).isEqualTo(deadRunning(locked).jobId());
            } finally {
                finishProbe.countDown();
                finishBusy.countDown();
            }
            assertThat(result.get(5, java.util.concurrent.TimeUnit.SECONDS).state()).isEqualTo(AsyncIndexState.REUSED);
        }
    }

    private static void await(java.util.concurrent.CountDownLatch latch) {
        try {
            assertThat(latch.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    /** C4 (negative): persisted STALE_LOCK + NO manifest (NONE probe) → stays STALE_LOCK; recovery WARN ABSENT. */
    @Test
    void persistedStaleLockWithoutManifestStaysStaleLock() {
        Path root = tempDir.resolve("c4-no-manifest");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        store.save(root, staleLock(root));
        AsyncIndexingCoordinator coordinator = coordinator(store, ManifestFreshnessProbe.NONE);

        AsyncIndexJobState state = coordinator.status(root);

        assertThat(state.state()).isEqualTo(AsyncIndexState.STALE_LOCK);
        assertThat(state.artifactGenerationId()).isEqualTo(PRIOR_GEN);
        assertThat(state.diagnostics()).extracting(Diagnostic::code).containsExactly("index.stale_lock");
        assertThat(state.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.stale_lock_recovered");
        coordinator.close();
    }

    /** C6a (MANDATORY): persisted STALE_LOCK + FRESH probe BUT writer lock HELD → STALE_LOCK verbatim, no recovery. */
    @Test
    void persistedStaleLockWithHeldLockStaysStaleLockVerbatim() {
        Path root = tempDir.resolve("c6a-held-lock-stale");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        store.save(root, staleLock(root));
        AsyncIndexingCoordinator coordinator = coordinator(store, freshProbe(RECOVERED_GEN));
        IndexWriterLock writerLock = new IndexWriterLock();

        try (IndexWriterLock.LockHandle ignored = writerLock.tryAcquire(root).orElseThrow()) {
            AsyncIndexJobState state = coordinator.status(root);

            assertThat(state.state()).isEqualTo(AsyncIndexState.STALE_LOCK);
            assertThat(state.artifactGenerationId()).isEqualTo(PRIOR_GEN);
            assertThat(state.diagnostics()).extracting(Diagnostic::code).containsExactly("index.stale_lock");
            assertThat(state.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.stale_lock_recovered");
        } finally {
            coordinator.close();
        }
    }

    /** C6b (MANDATORY): persisted dead-RUNNING + writer lock HELD → existing foreign-writer behavior; no recovery. */
    @Test
    void deadRunningWithHeldLockReportsForeignWriter() {
        Path root = tempDir.resolve("c6b-held-lock-foreign");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        store.save(root, deadRunning(root));
        AsyncIndexingCoordinator coordinator = coordinator(store, freshProbe(RECOVERED_GEN));
        IndexWriterLock writerLock = new IndexWriterLock();

        try (IndexWriterLock.LockHandle ignored = writerLock.tryAcquire(root).orElseThrow()) {
            AsyncIndexJobState state = coordinator.status(root);

            assertThat(state.state()).isEqualTo(AsyncIndexState.RUNNING);
            assertThat(state.jobId()).isNull();
            assertThat(state.diagnostics()).extracting(Diagnostic::code).containsExactly("index.duplicate_writer");
            assertThat(state.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.stale_lock_recovered");
        } finally {
            coordinator.close();
        }
    }

    /** C12: the recovered REUSED record's validationSummary is pinned to the stored record's summary (FR-015 / M-3). */
    @Test
    void recoveredRecordValidationSummaryIsPinnedToStoredSummary() {
        Path root = tempDir.resolve("c12-summary-pin");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        IndexingValidationSummary pinnedSummary = deliberateSummary();
        store.save(root, staleLockWithSummary(root, pinnedSummary));
        AsyncIndexingCoordinator coordinator = coordinator(store, freshProbe(RECOVERED_GEN));

        AsyncIndexJobState state = coordinator.status(root);

        assertThat(state.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(state.validationSummary()).isEqualTo(pinnedSummary);
        assertThat(state.validationSummary().generationId()).isEqualTo(PRIOR_GEN);
        coordinator.close();
    }

    // ---- helpers ----

    private AsyncIndexingCoordinator coordinator(AsyncIndexJobStore store, ManifestFreshnessProbe probe) {
        return new AsyncIndexingCoordinator(store, new IndexWriterLock(),
                (root, force) -> new AsyncIndexingCoordinator.IndexResult("unused", "unused", List.of(), null),
                FIXED_CLOCK, 1, probe);
    }

    private ManifestFreshnessProbe freshProbe(String generation) {
        return root -> Optional.of(generation);
    }

    private AsyncIndexJobState staleLock(Path root) {
        return staleLockWithSummary(root, null);
    }

    private AsyncIndexJobState staleLockWithSummary(Path root, IndexingValidationSummary summary) {
        Instant requestedAt = Instant.parse("2026-05-24T09:00:00Z");
        return new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174010",
                root.toAbsolutePath().normalize().toString(), AsyncIndexState.STALE_LOCK, requestedAt,
                requestedAt.plusSeconds(1), requestedAt.plusSeconds(2), PRIOR_GEN, PRIOR_GEN, null, 0,
                List.of(new Diagnostic("index.stale_lock", DiagnosticSeverity.WARN,
                        "A previously recorded indexing job is no longer running.", List.of(), null, List.of(),
                        "Poll index_status.", PRIOR_GEN, "async-indexing-coordinator")),
                summary);
    }

    private AsyncIndexJobState deadRunning(Path root) {
        Instant requestedAt = Instant.parse("2026-05-24T09:00:00Z");
        return new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174011",
                root.toAbsolutePath().normalize().toString(), AsyncIndexState.RUNNING, requestedAt,
                requestedAt.plusSeconds(1), null, PRIOR_GEN, PRIOR_GEN, null, 0, List.of(), null);
    }

    private IndexingValidationSummary deliberateSummary() {
        return new IndexingValidationSummary(PRIOR_GEN, PRIOR_GEN, PRIOR_GEN, GenerationFreshnessState.CURRENT,
                0L, List.of(), 1, java.util.Map.of(), 0, 0, java.util.Map.of(), java.util.Map.of(),
                List.of(), java.util.Map.of(), false,
                IndexingValidationSummary.Truncation.none(1), List.of());
    }
}
