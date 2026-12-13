package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncIndexingCoordinatorTest {
    @TempDir
    Path tempDir;

    @Test
    void sameRootDuplicateReturnsExistingMcpJobAndStartsNoExtraRunner() {
        Path projectRoot = tempDir.resolve("same-root");
        BlockingRunner runner = new BlockingRunner();
        AsyncIndexingCoordinator coordinator = coordinator(runner);

        try {
            AsyncIndexJobState first = coordinator.submit(projectRoot, false, 300);
            runner.awaitStarted();
            AsyncIndexJobState duplicate = coordinator.submit(projectRoot, false, 300);

            assertThat(first.state()).isEqualTo(AsyncIndexState.RUNNING);
            assertThat(duplicate.jobId()).isEqualTo(first.jobId());
            assertThat(duplicate.state()).isEqualTo(AsyncIndexState.RUNNING);
            assertThat(runner.startedCount()).isEqualTo(1);
            assertThat(duplicate.diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("index.duplicate_writer");
            runner.release();
            awaitState(coordinator, projectRoot, AsyncIndexState.SUCCEEDED);
        } finally {
            runner.release();
            coordinator.close();
        }
    }

    @Test
    void foreignSameRootWriterReturnsRunningWithNullJobIdAndNoRunner() {
        Path projectRoot = tempDir.resolve("foreign-root");
        BlockingRunner runner = new BlockingRunner();
        AsyncIndexingCoordinator coordinator = coordinator(runner);
        IndexWriterLock writerLock = new IndexWriterLock();

        try (IndexWriterLock.LockHandle ignored = writerLock.tryAcquire(projectRoot).orElseThrow()) {
            AsyncIndexJobState observed = coordinator.submit(projectRoot, true, 300);

            assertThat(observed.state()).isEqualTo(AsyncIndexState.RUNNING);
            assertThat(observed.jobId()).isNull();
            assertThat(observed.startedAt()).isNull();
            assertThat(observed.diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("index.duplicate_writer");
            assertThat(runner.startedCount()).isZero();
        } finally {
            coordinator.close();
        }
    }

    @Test
    void liveRunningAndQueuedStatusReportsElapsedTimeInCurrentState() {
        BlockingRunner runner = new BlockingRunner();
        MutableClock clock = new MutableClock(Instant.parse("2026-05-24T10:15:30Z"));
        AsyncIndexingCoordinator coordinator = new AsyncIndexingCoordinator(
                new AsyncIndexJobStore(), new IndexWriterLock(), runner, clock, 1);

        try {
            Path activeRoot = tempDir.resolve("active-elapsed");
            Path queuedRoot = tempDir.resolve("queued-elapsed");
            coordinator.submit(activeRoot, false, 300);
            runner.awaitStarted();
            coordinator.submit(queuedRoot, false, 300);
            clock.advanceSeconds(17);

            AsyncIndexJobState running = coordinator.status(activeRoot);
            AsyncIndexJobState queued = coordinator.status(queuedRoot);

            assertThat(running.timeInStateSeconds()).isEqualTo(17);
            assertThat(queued.timeInStateSeconds()).isEqualTo(17);
            runner.release();
            awaitState(coordinator, activeRoot, AsyncIndexState.SUCCEEDED);
            awaitState(coordinator, queuedRoot, AsyncIndexState.SUCCEEDED);
        } finally {
            runner.release();
            coordinator.close();
        }
    }

    @Test
    void differentRootSubmissionQueuesWhenGlobalCapIsFull() {
        BlockingRunner runner = new BlockingRunner();
        AsyncIndexingCoordinator coordinator = coordinator(runner);

        try {
            Path activeRoot = tempDir.resolve("active");
            Path queuedRoot = tempDir.resolve("queued");
            AsyncIndexJobState active = coordinator.submit(activeRoot, false, 300);
            runner.awaitStarted();
            AsyncIndexJobState queued = coordinator.submit(queuedRoot, false, 300);

            assertThat(active.state()).isEqualTo(AsyncIndexState.RUNNING);
            assertThat(active.queuePosition()).isNull();
            assertThat(queued.state()).isEqualTo(AsyncIndexState.ACCEPTED);
            assertThat(queued.startedAt()).isNull();
            assertThat(queued.queuePosition()).isEqualTo(1);
            assertThat(runner.startedCount()).isEqualTo(1);
            runner.release();
            awaitState(coordinator, activeRoot, AsyncIndexState.SUCCEEDED);
            awaitState(coordinator, queuedRoot, AsyncIndexState.SUCCEEDED);
        } finally {
            runner.release();
            coordinator.close();
        }
    }

    @Test
    void invalidFreshnessTtlReturnsNotIndexedAndStartsNoRunnerWithoutCompletedGeneration() {
        BlockingRunner runner = new BlockingRunner();
        AsyncIndexingCoordinator coordinator = coordinator(runner);

        AsyncIndexJobState state = coordinator.submit(tempDir.resolve("invalid-ttl"), false, -1);

        assertThat(state.state()).isEqualTo(AsyncIndexState.NOT_INDEXED);
        assertThat(state.jobId()).isNull();
        assertThat(state.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("index.invalid_freshness_ttl");
        assertThat(runner.startedCount()).isZero();
        coordinator.close();
    }

    @Test
    void invalidFreshnessTtlReusesPriorCompletedGenerationAndStartsNoRunner() {
        Path projectRoot = tempDir.resolve("invalid-ttl-reuse");
        BlockingRunner runner = new BlockingRunner();
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        Instant completedAt = Instant.parse("2026-05-24T09:00:00Z");
        store.save(projectRoot, new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174002",
                projectRoot.toAbsolutePath().normalize().toString(), AsyncIndexState.SUCCEEDED, completedAt,
                completedAt.plusSeconds(1), completedAt.plusSeconds(2), "generation-prior-artifacts",
                "generation-prior-graph", null, 0, List.of(), null));
        AsyncIndexingCoordinator coordinator = new AsyncIndexingCoordinator(store, new IndexWriterLock(), runner,
                Clock.fixed(Instant.parse("2026-05-24T10:15:30Z"), ZoneOffset.UTC), 1);

        AsyncIndexJobState state = coordinator.submit(projectRoot, false, 86_401);

        assertThat(state.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(state.jobId()).isEqualTo("index-job-123e4567-e89b-12d3-a456-426614174002");
        assertThat(state.startedAt()).isEqualTo(completedAt.plusSeconds(1));
        assertThat(state.completedAt()).isEqualTo(Instant.parse("2026-05-24T10:15:30Z"));
        assertThat(state.queuePosition()).isNull();
        assertThat(state.timeInStateSeconds()).isZero();
        assertThat(state.artifactGenerationId()).isEqualTo("generation-prior-artifacts");
        assertThat(state.graphGenerationId()).isEqualTo("generation-prior-graph");
        assertThat(state.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("index.invalid_freshness_ttl");
        assertThat(runner.startedCount()).isZero();
        coordinator.close();
    }

    @Test
    void persistedRunningStateWithoutLiveWriterReportsStaleLockAfterRestart() {
        Path projectRoot = tempDir.resolve("stale-running");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        Instant requestedAt = Instant.parse("2026-05-24T09:00:00Z");
        store.save(projectRoot, new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174000",
                projectRoot.toAbsolutePath().normalize().toString(), AsyncIndexState.RUNNING, requestedAt,
                requestedAt.plusSeconds(1), null, "generation-prior-artifacts", "generation-prior-graph",
                null, 0, List.of(), null));
        AsyncIndexingCoordinator coordinator = new AsyncIndexingCoordinator(store, new IndexWriterLock(),
                new BlockingRunner(), Clock.fixed(Instant.parse("2026-05-24T10:15:30Z"), ZoneOffset.UTC), 1);

        AsyncIndexJobState state = coordinator.status(projectRoot);

        assertThat(state.state()).isEqualTo(AsyncIndexState.STALE_LOCK);
        assertThat(state.artifactGenerationId()).isEqualTo("generation-prior-artifacts");
        assertThat(state.graphGenerationId()).isEqualTo("generation-prior-graph");
        assertThat(state.diagnostics()).extracting(Diagnostic::code).containsExactly("index.stale_lock");
        coordinator.close();
    }

    @Test
    void failedForcedRunPreservesPriorCompletedGenerationIds() {
        Path projectRoot = tempDir.resolve("failed-with-prior");
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        Instant completedAt = Instant.parse("2026-05-24T09:00:00Z");
        store.save(projectRoot, new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174001",
                projectRoot.toAbsolutePath().normalize().toString(), AsyncIndexState.SUCCEEDED, completedAt,
                completedAt.plusSeconds(1), completedAt.plusSeconds(2), "generation-prior-artifacts",
                "generation-prior-graph", null, 0, List.of(), null));
        AsyncIndexingCoordinator coordinator = new AsyncIndexingCoordinator(store, new IndexWriterLock(),
                (root, force) -> {
                    throw new IllegalStateException("synthetic runner failure");
                },
                Clock.fixed(Instant.parse("2026-05-24T10:15:30Z"), ZoneOffset.UTC), 1);

        AsyncIndexJobState running = coordinator.submit(projectRoot, true, 300);
        AsyncIndexJobState failed = awaitState(coordinator, projectRoot, AsyncIndexState.FAILED);

        assertThat(running.state()).isEqualTo(AsyncIndexState.RUNNING);
        assertThat(failed.artifactGenerationId()).isEqualTo("generation-prior-artifacts");
        assertThat(failed.graphGenerationId()).isEqualTo("generation-prior-graph");
        assertThat(failed.diagnostics()).extracting(Diagnostic::code).containsExactly("index.job_failed");
        coordinator.close();
    }

    // -----------------------------------------------------------------------
    // Regression tests: force flag must be threaded end-to-end to the runner
    // (Bug: before the fix, runJob called runner.run(root) ignoring force)
    // -----------------------------------------------------------------------

    @Test
    void forceTrueIsPassedToRunnerWhenSubmittingImmediateJob() throws Exception {
        ForceCapturingRunner runner = new ForceCapturingRunner();
        AsyncIndexingCoordinator coordinator = coordinator(runner);

        coordinator.submit(tempDir.resolve("force-immediate"), true, 300);
        awaitState(coordinator, tempDir.resolve("force-immediate"), AsyncIndexState.SUCCEEDED);

        assertThat(runner.capturedForce()).as("force=true submitted must be seen by runner").containsExactly(true);
        coordinator.close();
    }

    @Test
    void forceFalseIsPassedToRunnerWhenSubmittingImmediateJob() throws Exception {
        ForceCapturingRunner runner = new ForceCapturingRunner();
        AsyncIndexingCoordinator coordinator = coordinator(runner);

        coordinator.submit(tempDir.resolve("noforce-immediate"), false, 300);
        awaitState(coordinator, tempDir.resolve("noforce-immediate"), AsyncIndexState.SUCCEEDED);

        assertThat(runner.capturedForce()).as("force=false submitted must be seen by runner").containsExactly(false);
        coordinator.close();
    }

    @Test
    void forceTrueIsPreservedThroughQueueForQueuedJob() throws Exception {
        // Use a combined runner that blocks on the first call then records force on subsequent calls
        List<Boolean> capturedForces = new ArrayList<>();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch firstRelease = new CountDownLatch(1);
        AsyncIndexingCoordinator coordinator = new AsyncIndexingCoordinator(
                new AsyncIndexJobStore(),
                new IndexWriterLock(),
                (root, force) -> {
                    capturedForces.add(force);
                    if (capturedForces.size() == 1) {
                        firstStarted.countDown();
                        try {
                            firstRelease.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return new AsyncIndexingCoordinator.IndexResult(
                            "gen-" + capturedForces.size(), "graph-" + capturedForces.size(), List.of(), null);
                },
                Clock.fixed(Instant.parse("2026-05-24T10:15:30Z"), ZoneOffset.UTC),
                1);

        Path activeRoot = tempDir.resolve("queued-force-active");
        Path queuedRoot = tempDir.resolve("queued-force-queued");
        coordinator.submit(activeRoot, false, 300);
        assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
        // Queue a force=true job for a different root
        coordinator.submit(queuedRoot, true, 300);
        // Release the active job so the queued one starts
        firstRelease.countDown();
        awaitState(coordinator, activeRoot, AsyncIndexState.SUCCEEDED);
        awaitState(coordinator, queuedRoot, AsyncIndexState.SUCCEEDED);

        assertThat(capturedForces).as("queued force=true must be preserved and seen by runner")
                .hasSize(2)
                .containsExactly(false, true);
        coordinator.close();
    }

    private AsyncIndexingCoordinator coordinator(AsyncIndexingCoordinator.IndexRunner runner) {
        return new AsyncIndexingCoordinator(
                new AsyncIndexJobStore(),
                new IndexWriterLock(),
                runner,
                Clock.fixed(Instant.parse("2026-05-24T10:15:30Z"), ZoneOffset.UTC),
                1);
    }

    private AsyncIndexJobState awaitState(
            AsyncIndexingCoordinator coordinator,
            Path projectRoot,
            AsyncIndexState expected
    ) {
        AwaitUntil.awaitUntil(
                () -> coordinator.status(projectRoot).state() == expected,
                Duration.ofSeconds(5));
        return coordinator.status(projectRoot);
    }

    private static final class BlockingRunner implements AsyncIndexingCoordinator.IndexRunner {
        private final AtomicInteger started = new AtomicInteger();
        private final CountDownLatch startedSignal = new CountDownLatch(1);
        private final CountDownLatch releaseSignal = new CountDownLatch(1);

        @Override
        public AsyncIndexingCoordinator.IndexResult run(Path projectRoot, boolean force) {
            started.incrementAndGet();
            startedSignal.countDown();
            try {
                assertThat(releaseSignal.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
            return new AsyncIndexingCoordinator.IndexResult("generation-artifacts", "generation-graph",
                    List.of(), null);
        }

        void awaitStarted() {
            try {
                assertThat(startedSignal.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }

        void release() {
            releaseSignal.countDown();
        }

        int startedCount() {
            return started.get();
        }
    }

    private static final class ForceCapturingRunner implements AsyncIndexingCoordinator.IndexRunner {
        private final List<Boolean> forces = new ArrayList<>();

        @Override
        public synchronized AsyncIndexingCoordinator.IndexResult run(Path projectRoot, boolean force) {
            forces.add(force);
            return new AsyncIndexingCoordinator.IndexResult("generation-capturing", "graph-capturing", List.of(), null);
        }

        synchronized List<Boolean> capturedForce() {
            return List.copyOf(forces);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }

        void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
        }
    }
}
