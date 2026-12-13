package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.effective.retrieval.core.runtime.index.AsyncIndexState.ACCEPTED;
import static io.effective.retrieval.core.runtime.index.AsyncIndexState.RUNNING;
import static io.effective.retrieval.core.runtime.index.AsyncIndexState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 437: accepted async index jobs survive failed queue transitions. Every case uses the real store, real
 * writer locks and latch-gated owned runners; faults enter only through subclassed store/lock seams.
 */
class AsyncQueueFailureSafetyTest {
    // Literal, not the catalog constant, so this suite compiled against the pre-fix production code.
    private static final String RETRY = "index.queue_retry_required";
    private static final String DUPLICATE = "index.duplicate_writer";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-10T12:00:00Z"), ZoneOffset.UTC);
    private static final Duration WAIT = Duration.ofSeconds(10);

    @TempDir
    Path tempDir;

    private final AtomicInteger injected = new AtomicInteger();
    private final FaultStore store = new FaultStore(injected);
    private final CountingLock lock = new CountingLock(injected);
    private final GatedRunner runner = new GatedRunner();
    private final List<AsyncIndexingCoordinator> coordinators = new ArrayList<>();
    private final Set<Path> roots = new LinkedHashSet<>();

    @AfterEach
    void awaitEveryWriterBeforeTempDirCleanup() {
        store.clearFaults();
        lock.failAcquire = root -> false;
        runner.releaseAll();
        coordinators.forEach(AsyncIndexingCoordinator::close);
        // A started job holds its root's writer lock until its terminal save has completed, and a closed
        // coordinator starts nothing new, so free locks mean no background write can outlive the TempDir.
        AwaitUntil.awaitUntil(() -> roots.stream().allMatch(AsyncQueueFailureSafetyTest::lockFree), WAIT);
    }

    @ParameterizedTest(name = "position write fails for queued entry {0}")
    @ValueSource(ints = {0, 1, 2})
    void failedPositionWriteKeepsEarlierFailingAndLaterJobsQueued(int failingIndex) throws IOException {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        List<Path> waiting = List.of(root("c"), root("d"), root("e"));
        assertThat(coordinator.submit(a, false, 300).state()).isEqualTo(RUNNING);
        runner.awaitStarted(a);
        assertThat(coordinator.submit(b, false, 300).queuePosition()).isEqualTo(1);
        List<AsyncIndexJobState> accepted = waiting.stream().map(r -> coordinator.submit(r, false, 300)).toList();
        assertThat(accepted).extracting(AsyncIndexJobState::queuePosition).containsExactly(2, 3, 4);
        Path failing = waiting.get(failingIndex);
        store.failBeforeSave = (r, s) -> r.equals(failing) && s.state() == ACCEPTED;

        runner.release(a);
        // b's runner needs the coordinator monitor that the completion drain holds through the refresh pass.
        runner.awaitStarted(b);

        assertThat(injected).hasValue(1);
        assertThat(coordinator.status(b).state()).isEqualTo(RUNNING);
        assertThat(lockFree(b)).as("the promoted job keeps its owner").isFalse();
        for (int i = 0; i < waiting.size(); i++) {
            Path queuedRoot = waiting.get(i);
            AsyncIndexJobState original = accepted.get(i);
            AsyncIndexJobState live = coordinator.status(queuedRoot);
            assertThat(live.state()).isEqualTo(ACCEPTED);
            assertThat(live.jobId()).isEqualTo(original.jobId());
            assertThat(live.requestedAt()).isEqualTo(original.requestedAt());
            assertThat(live.queuePosition()).isEqualTo(i + 1);
            assertThat(codes(live)).containsExactlyElementsOf(queuedRoot.equals(failing) ? List.of(RETRY) : List.of());
            AsyncIndexJobState durable = durable(queuedRoot).orElseThrow();
            assertThat(durable.jobId()).isEqualTo(original.jobId());
            assertThat(durable.state()).isEqualTo(ACCEPTED);
            assertThat(durable.queuePosition()).as("only the failed write keeps its last durable position")
                    .isEqualTo(queuedRoot.equals(failing) ? i + 2 : i + 1);
            assertThat(durable.diagnostics()).isEmpty();
        }
        store.clearFaults();

        List<Path> sequence = List.of(b, waiting.get(0), waiting.get(1), waiting.get(2));
        for (int i = 1; i < sequence.size(); i++) {
            runner.release(sequence.get(i - 1));
            runner.awaitStarted(sequence.get(i));
            AsyncIndexJobState promoted = coordinator.status(sequence.get(i));
            assertThat(promoted.state()).isEqualTo(RUNNING);
            assertThat(promoted.jobId()).isEqualTo(accepted.get(i - 1).jobId());
            assertThat(promoted.diagnostics()).as("promotion clears the transient retry warning").isEmpty();
            assertThat(raw(sequence.get(i))).contains("\"RUNNING\"").doesNotContain(RETRY);
            for (Path stillQueued : waiting.subList(i, waiting.size())) {
                assertThat(codes(coordinator.status(stillQueued))).as("retry warning is sticky until promotion")
                        .containsExactlyElementsOf(stillQueued.equals(failing) ? List.of(RETRY) : List.of());
            }
        }
        runner.release(waiting.get(2));
        for (int i = 0; i < waiting.size(); i++) {
            AsyncIndexJobState terminal = awaitDurable(waiting.get(i), SUCCEEDED);
            assertThat(terminal.jobId()).isEqualTo(accepted.get(i).jobId());
            assertThat(raw(waiting.get(i))).doesNotContain(RETRY);
        }
        assertThat(runner.runs()).containsExactly("a", "b", "c", "d", "e");
    }

    @ParameterizedTest
    @EnumSource(PromotionFailure.class)
    void failedPromotionKeepsOriginalJobAndHealthyNeighborUsesTheSlot(PromotionFailure failure) throws IOException {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        Path c = root("c");
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, true, 300);
        coordinator.submit(c, false, 300);
        switch (failure) {
            case ACQUIRE -> lock.failAcquire = b::equals;
            case LOAD -> store.failLoad = b::equals;
            case SAVE_RUNNING -> store.failBeforeSave = (r, s) -> r.equals(b) && s.state() == RUNNING;
        }

        runner.release(a);
        runner.awaitStarted(c);

        assertThat(injected).as("one promotion and at most one refresh attempt per trigger")
                .hasValue(failure == PromotionFailure.SAVE_RUNNING ? 1 : 2);
        AsyncIndexJobState pending = coordinator.status(b);
        assertThat(pending.state()).isEqualTo(ACCEPTED);
        assertThat(pending.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(pending.requestedAt()).isEqualTo(acceptedB.requestedAt());
        assertThat(pending.queuePosition()).isEqualTo(1);
        assertThat(codes(pending)).containsExactly(RETRY);
        Diagnostic retry = pending.diagnostics().getFirst();
        assertThat(retry.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(retry.recommendedAction()).contains("manage_project_index action=reindex")
                .contains("same projectRoot").doesNotContain("injected");
        assertThat(retry.message()).doesNotContain("injected");
        assertThat(durable(b).orElseThrow()).extracting(AsyncIndexJobState::jobId, AsyncIndexJobState::state)
                .containsExactly(acceptedB.jobId(), ACCEPTED);
        assertThat(durable(b).orElseThrow().diagnostics()).isEmpty();
        assertThat(lockFree(b)).as("a failed promotion releases the owner it acquired").isTrue();
        assertThat(coordinator.status(c).state()).isEqualTo(RUNNING);
        store.clearFaults();
        lock.failAcquire = root -> false;

        AsyncIndexJobState stillFull = coordinator.submit(b, false, 300);
        assertThat(stillFull.state()).isEqualTo(ACCEPTED);
        assertThat(stillFull.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(stillFull.queuePosition()).isEqualTo(1);
        assertThat(codes(stillFull)).containsExactly(RETRY, DUPLICATE);
        assertThat(codes(coordinator.status(b))).as("duplicate warning is response-only").containsExactly(RETRY);
        // That pass rewrote b's durable position; the live warning must not travel with it.
        assertThat(durable(b).orElseThrow()).extracting(AsyncIndexJobState::state, AsyncIndexJobState::queuePosition)
                .containsExactly(ACCEPTED, 1);
        assertThat(raw(b)).doesNotContain(RETRY);
        assertThat(runner.hasStarted(b)).isFalse();

        runner.release(c);
        runner.awaitStarted(b);
        AsyncIndexJobState promoted = coordinator.status(b);
        assertThat(promoted.state()).isEqualTo(RUNNING);
        assertThat(promoted.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(promoted.diagnostics()).isEmpty();
        assertThat(raw(b)).contains("\"RUNNING\"").doesNotContain(RETRY);
        runner.release(b);
        assertThat(awaitDurable(b, SUCCEEDED).jobId()).isEqualTo(acceptedB.jobId());
        assertThat(raw(b)).doesNotContain(RETRY);
        assertThat(runner.runs()).containsExactly("a", "c", "b");
        assertThat(runner.force("b")).as("original queued force wins over the resubmission").isTrue();
    }

    @Test
    void busyQueuedRootStaysPendingAndOnlyAnExplicitRetryStartsIt() {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        Path c = root("c");
        Path d = root("d");
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, false, 300);
        coordinator.submit(c, false, 300);

        try (var foreign = new IndexWriterLock().tryAcquire(b).orElseThrow()) {
            int before = lock.attempts(b);
            runner.release(a);
            runner.awaitStarted(c);
            assertThat(lock.attempts(b) - before).as("one promotion and one refresh attempt").isEqualTo(2);
            AsyncIndexJobState busy = coordinator.status(b);
            assertThat(busy.state()).isEqualTo(ACCEPTED);
            assertThat(busy.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(busy.queuePosition()).isEqualTo(1);
            assertThat(codes(busy)).containsExactly(RETRY);

            awaitCompletionDrain(coordinator, c, b, lock.attempts(b) + 2);
            for (int poll = 0; poll < 3; poll++) {
                assertThat(codes(coordinator.status(b))).as("no accumulation").containsExactly(RETRY);
            }
            assertThat(runner.hasStarted(b)).isFalse();

            AsyncIndexJobState bypass = coordinator.submit(d, false, 300);
            assertThat(bypass.state()).as("a fresh root still uses a free slot").isEqualTo(RUNNING);
            runner.awaitStarted(d);
            assertThat(coordinator.status(b).queuePosition()).isEqualTo(1);
            awaitCompletionDrain(coordinator, d, b, lock.attempts(b) + 2);
        }

        AsyncIndexJobState polled = coordinator.status(b);
        assertThat(polled.state()).isEqualTo(ACCEPTED);
        assertThat(codes(polled)).containsExactly(RETRY);
        assertThat(runner.hasStarted(b)).as("polling never schedules work").isFalse();

        AsyncIndexJobState retried = coordinator.submit(b, false, 300);
        assertThat(retried.state()).isEqualTo(RUNNING);
        assertThat(retried.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(retried.requestedAt()).isEqualTo(acceptedB.requestedAt());
        assertThat(retried.diagnostics()).isEmpty();
        runner.awaitStarted(b);
        runner.release(b);
        assertThat(awaitDurable(b, SUCCEEDED).jobId()).isEqualTo(acceptedB.jobId());
        assertThat(runner.runs()).containsExactly("a", "c", "d", "b");
    }

    @Test
    void pendingResubmissionAtFullCapacityRefreshesEveryQueuedJob() {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        Path c = root("c");
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, false, 300);
        AsyncIndexJobState acceptedC = coordinator.submit(c, false, 300);

        try (var foreign = new IndexWriterLock().tryAcquire(c).orElseThrow()) {
            AsyncIndexJobState resubmittedB = coordinator.submit(b, false, 300);
            assertThat(resubmittedB.state()).isEqualTo(ACCEPTED);
            assertThat(resubmittedB.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(resubmittedB.queuePosition()).isEqualTo(1);
            assertThat(codes(resubmittedB)).as("an unaffected entry inherits no retry warning")
                    .containsExactly(DUPLICATE);
            AsyncIndexJobState busyC = coordinator.status(c);
            assertThat(busyC.queuePosition()).isEqualTo(2);
            assertThat(codes(busyC)).as("the resubmission refreshed the whole queue").containsExactly(RETRY);

            AsyncIndexJobState resubmittedC = coordinator.submit(c, false, 300);
            assertThat(resubmittedC.jobId()).isEqualTo(acceptedC.jobId());
            assertThat(resubmittedC.queuePosition()).isEqualTo(2);
            assertThat(codes(resubmittedC)).containsExactly(RETRY, DUPLICATE);
            assertThat(codes(coordinator.status(c))).containsExactly(RETRY);
            assertThat(durable(c).orElseThrow().diagnostics()).isEmpty();
        }
        assertThat(runner.runs()).containsExactly("a");

        runner.release(a);
        runner.awaitStarted(b);
        runner.release(b);
        runner.awaitStarted(c);
        assertThat(coordinator.status(c).diagnostics()).isEmpty();
        runner.release(c);
        assertThat(awaitDurable(c, SUCCEEDED).jobId()).isEqualTo(acceptedC.jobId());
        assertThat(runner.runs()).containsExactly("a", "b", "c");
    }

    @Test
    void resubmissionWithAFreeSlotWhileTheFaultPersistsStaysQueuedAfterOneAttempt() {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, false, 300);
        store.failLoad = b::equals;
        awaitCompletionDrain(coordinator, a, b, lock.attempts(b) + 2);
        assertThat(injected).hasValue(2);

        AsyncIndexJobState retried = coordinator.submit(b, false, 300);

        assertThat(retried.state()).as("the slot is free but the load still fails").isEqualTo(ACCEPTED);
        assertThat(retried.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(retried.queuePosition()).isEqualTo(1);
        assertThat(codes(retried)).containsExactly(RETRY, DUPLICATE);
        assertThat(injected).as("one promotion and one refresh load per resubmission").hasValue(4);
        assertThat(lockFree(b)).isTrue();
        assertThat(runner.hasStarted(b)).isFalse();
        store.clearFaults();

        AsyncIndexJobState dispatched = coordinator.submit(b, false, 300);
        assertThat(dispatched.state()).isEqualTo(RUNNING);
        assertThat(dispatched.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(dispatched.diagnostics()).isEmpty();
        runner.awaitStarted(b);
        runner.release(b);
        assertThat(awaitDurable(b, SUCCEEDED).jobId()).isEqualTo(acceptedB.jobId());
        assertThat(runner.runs()).containsExactly("a", "b");
    }

    @Test
    void resubmissionThatRetiresTheEntryReturnsOrdinaryStatusAndOnlyTheNextReindexAdmitsAFreshJob()
            throws IOException {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, false, 300);
        try (var otherWriter = new IndexWriterLock().tryAcquire(b).orElseThrow()) {
            awaitCompletionDrain(coordinator, a, b, lock.attempts(b) + 2);
            Files.delete(AsyncIndexJobStore.statePath(b));
        }
        assertThat(coordinator.status(b).jobId()).as("still queued while idle").isEqualTo(acceptedB.jobId());

        AsyncIndexJobState retired = coordinator.submit(b, false, 300);

        assertThat(retired.state()).isEqualTo(AsyncIndexState.NOT_INDEXED);
        assertThat(retired.jobId()).isNull();
        assertThat(codes(retired)).containsExactly("index.not_indexed");
        assertThat(runner.hasStarted(b)).as("retirement admits nothing in the same call").isFalse();
        assertThat(durable(b)).isEmpty();

        AsyncIndexJobState fresh = coordinator.submit(b, false, 300);
        assertThat(fresh.state()).isEqualTo(RUNNING);
        assertThat(fresh.jobId()).isNotEqualTo(acceptedB.jobId());
        runner.awaitStarted(b);
        runner.release(b);
        assertThat(awaitDurable(b, SUCCEEDED).jobId()).isEqualTo(fresh.jobId());
        assertThat(runner.runs()).containsExactly("a", "b");
    }

    @ParameterizedTest
    @EnumSource(DurableRecord.class)
    void queuedJobRetiresOnlyOnVerifiedSupersessionAndRetriesItsOwnUnfinishedRecord(DurableRecord record)
            throws IOException {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, false, 300);
        AsyncIndexJobState replacement = record.replace(acceptedB);
        try (var otherWriter = new IndexWriterLock().tryAcquire(b).orElseThrow()) {
            if (replacement == null) {
                Files.delete(AsyncIndexJobStore.statePath(b));
            } else {
                new AsyncIndexJobStore().save(b, replacement);
            }
        }
        int before = lock.attempts(b);

        if (record.retryable) {
            runner.release(a);
            runner.awaitStarted(b);
            AsyncIndexJobState promoted = coordinator.status(b);
            assertThat(promoted.state()).isEqualTo(RUNNING);
            assertThat(promoted.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(promoted.diagnostics()).isEmpty();
            runner.release(b);
            assertThat(awaitDurable(b, SUCCEEDED).jobId()).isEqualTo(acceptedB.jobId());
            assertThat(runner.runs()).containsExactly("a", "b");
            return;
        }
        awaitCompletionDrain(coordinator, a, b, before + 1);
        AsyncIndexJobState observed = coordinator.status(b);
        if (replacement == null) {
            assertThat(observed.state()).isEqualTo(AsyncIndexState.NOT_INDEXED);
            assertThat(observed.jobId()).isNull();
            assertThat(codes(observed)).containsExactly("index.not_indexed");
        } else {
            assertThat(observed).isEqualTo(replacement);
        }
        assertThat(durable(b)).isEqualTo(Optional.ofNullable(replacement));
        assertThat(runner.hasStarted(b)).as("a verified completed record is never re-run").isFalse();
        assertThat(runner.runs()).containsExactly("a");
    }

    @Test
    void closeDropsOnlyTheLiveQueueKeepsTheStartedOwnerAndRejectsSubmissions() {
        var coordinator = coordinator();
        Path a = root("a");
        Path b = root("b");
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, false, 300);

        coordinator.close();

        assertThatThrownBy(() -> coordinator.submit(b, false, 300)).isInstanceOf(IllegalStateException.class)
                .hasMessage("Indexing coordinator is closed.");
        assertThat(lockFree(a)).as("close never releases a started job's owner").isFalse();
        runner.release(a);
        AwaitUntil.awaitUntil(() -> lockFree(a), WAIT);
        assertThat(durable(a).orElseThrow().state()).isEqualTo(SUCCEEDED);
        assertThat(durable(b).orElseThrow()).extracting(AsyncIndexJobState::jobId, AsyncIndexJobState::state)
                .containsExactly(acceptedB.jobId(), ACCEPTED);
        assertThat(runner.runs()).containsExactly("a");
    }

    @Test
    void partialRunningCommitKeepsTheLiveJobAndRetryCapturesTheCurrentPublicationEpoch() throws Exception {
        Path a = root("a");
        Path b = root("b");
        try (var generations = new GenerationFixture(b)) {
            generations.coordinator.index(b);
            String failedAttemptEpoch = epoch(b);
            var coordinator = coordinator();
            AsyncIndexJobState acceptedB = partiallyCommittedQueuedJob(coordinator, a, b, failedAttemptEpoch);

            var otherProcess = new AsyncIndexingCoordinator(new AsyncIndexJobStore(), new IndexWriterLock(),
                    runner, CLOCK, 1, ManifestFreshnessProbe.NONE);
            coordinators.add(otherProcess);
            AsyncIndexJobState stale = otherProcess.status(b);
            assertThat(stale.state()).isEqualTo(AsyncIndexState.STALE_LOCK);
            assertThat(stale.jobId()).isEqualTo(acceptedB.jobId());
            generations.editAlpha("publishedAfterTheFailedAttempt");
            generations.coordinator.index(b);
            String retryEpoch = epoch(b);
            assertThat(retryEpoch).isNotEqualTo(failedAttemptEpoch);

            AsyncIndexJobState retried = coordinator.submit(b, false, 300);

            assertThat(retried.state()).isEqualTo(RUNNING);
            assertThat(retried.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(retried.diagnostics()).isEmpty();
            assertThat(retried.startingPublicationEpoch()).isEqualTo(retryEpoch);
            assertThat(durable(b).orElseThrow().startingPublicationEpoch()).isEqualTo(retryEpoch);
            runner.awaitStarted(b);
            runner.release(b);
            assertThat(awaitDurable(b, SUCCEEDED).jobId()).isEqualTo(acceptedB.jobId());
            assertThat(runner.runs()).containsExactly("a", "b");
        }
    }

    @Test
    void anotherProcessRecoveringThePartialAttemptRetiresTheQueuedJob() throws Exception {
        Path a = root("a");
        Path b = root("b");
        try (var generations = new GenerationFixture(b)) {
            generations.coordinator.index(b);
            var coordinator = coordinator();
            AsyncIndexJobState acceptedB = partiallyCommittedQueuedJob(coordinator, a, b, epoch(b));
            generations.editAlpha("completedByAnotherWriter");
            String published = generations.coordinator.index(b).generationId();

            var otherProcess = new AsyncIndexingCoordinator(new AsyncIndexJobStore(), new IndexWriterLock(),
                    runner, CLOCK, 1, ManifestFreshnessProbe.manifestBacked());
            coordinators.add(otherProcess);
            AsyncIndexJobState recovered = otherProcess.status(b);
            assertThat(recovered.state()).isEqualTo(AsyncIndexState.REUSED);
            assertThat(recovered.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(recovered.artifactGenerationId()).isEqualTo(published);

            AsyncIndexJobState retried = coordinator.submit(b, false, 300);

            assertThat(retried).as("retirement returns the ordinary status and admits nothing new")
                    .isEqualTo(durable(b).orElseThrow());
            assertThat(retried.state()).isEqualTo(AsyncIndexState.REUSED);
            assertThat(coordinator.status(b)).isEqualTo(retried);
            assertThat(runner.hasStarted(b)).isFalse();
            assertThat(runner.runs()).containsExactly("a");
        }
    }

    /** Leaves b queued with a durable RUNNING whose save reported failure after committing. */
    private AsyncIndexJobState partiallyCommittedQueuedJob(AsyncIndexingCoordinator coordinator, Path a, Path b,
            String expectedEpoch) throws IOException {
        coordinator.submit(a, false, 300);
        runner.awaitStarted(a);
        AsyncIndexJobState acceptedB = coordinator.submit(b, false, 300);
        store.failAfterSave = (r, s) -> r.equals(b) && s.state() == RUNNING;
        int before = lock.attempts(b);

        awaitCompletionDrain(coordinator, a, b, before + 2);
        store.clearFaults();

        assertThat(injected).hasValue(1);
        AsyncIndexJobState committed = durable(b).orElseThrow();
        assertThat(committed.state()).isEqualTo(RUNNING);
        assertThat(committed.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(committed.startingPublicationEpoch()).isEqualTo(expectedEpoch);
        byte[] committedBytes = Files.readAllBytes(AsyncIndexJobStore.statePath(b));
        AsyncIndexJobState live = coordinator.status(b);
        assertThat(live.state()).isEqualTo(ACCEPTED);
        assertThat(live.jobId()).isEqualTo(acceptedB.jobId());
        assertThat(live.queuePosition()).isEqualTo(1);
        assertThat(codes(live)).containsExactly(RETRY);
        assertThat(lockFree(b)).as("owner released without a rollback write").isTrue();
        assertThat(Files.readAllBytes(AsyncIndexJobStore.statePath(b))).isEqualTo(committedBytes);
        assertThat(runner.hasStarted(b)).isFalse();
        return acceptedB;
    }

    /**
     * Waits until the completion drain after {@code finished} has made {@code attempts} lock attempts on
     * {@code queued}, then crosses the coordinator monitor so the rest of that drain has also finished.
     */
    private void awaitCompletionDrain(AsyncIndexingCoordinator coordinator, Path finished, Path queued,
            int attempts) {
        runner.release(finished);
        AwaitUntil.awaitUntil(() -> lock.attempts(queued) >= attempts, WAIT);
        coordinator.status(finished);
        assertThat(lock.attempts(queued)).isEqualTo(attempts);
    }

    private AsyncIndexingCoordinator coordinator() {
        var coordinator = new AsyncIndexingCoordinator(store, lock, runner, CLOCK, 1, ManifestFreshnessProbe.NONE);
        coordinators.add(coordinator);
        return coordinator;
    }

    private Path root(String name) {
        Path root = tempDir.resolve(name);
        roots.add(root);
        return root;
    }

    private static AsyncIndexJobState awaitDurable(Path root, AsyncIndexState expected) {
        AwaitUntil.awaitUntil(() -> durable(root).map(AsyncIndexJobState::state).orElse(null) == expected, WAIT);
        return durable(root).orElseThrow();
    }

    private static Optional<AsyncIndexJobState> durable(Path root) {
        return new AsyncIndexJobStore().load(root);
    }

    private static String raw(Path root) throws IOException {
        return Files.readString(AsyncIndexJobStore.statePath(root));
    }

    private static String epoch(Path root) {
        return GenerationPublication.inspect(root).epoch();
    }

    private static List<String> codes(AsyncIndexJobState state) {
        return state.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static boolean lockFree(Path root) {
        var probe = new IndexWriterLock().tryAcquire(root);
        probe.ifPresent(IndexWriterLock.LockHandle::close);
        return probe.isPresent();
    }

    enum PromotionFailure { ACQUIRE, LOAD, SAVE_RUNNING }

    enum DurableRecord {
        ABSENT(false),
        DIFFERENT_JOB(false),
        SAME_JOB_SUCCEEDED(false),
        SAME_JOB_REUSED(false),
        SAME_JOB_FAILED(false),
        SAME_JOB_RUNNING(true),
        SAME_JOB_STALE_LOCK(true);

        final boolean retryable;

        DurableRecord(boolean retryable) {
            this.retryable = retryable;
        }

        AsyncIndexJobState replace(AsyncIndexJobState accepted) {
            Instant at = CLOCK.instant();
            String id = accepted.jobId();
            return switch (this) {
                case ABSENT -> null;
                case DIFFERENT_JOB -> new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174437",
                        accepted.projectRoot(), SUCCEEDED, at, at, at, "generation-other", "generation-other",
                        null, 0, List.of(), null);
                case SAME_JOB_SUCCEEDED -> terminal(accepted, SUCCEEDED);
                case SAME_JOB_REUSED -> terminal(accepted, AsyncIndexState.REUSED);
                case SAME_JOB_FAILED -> terminal(accepted, AsyncIndexState.FAILED);
                case SAME_JOB_RUNNING -> new AsyncIndexJobState(id, accepted.projectRoot(), RUNNING, at, at, null,
                        null, null, null, 0, List.of(), null, "");
                case SAME_JOB_STALE_LOCK -> new AsyncIndexJobState(id, accepted.projectRoot(),
                        AsyncIndexState.STALE_LOCK, at, at, at, null, null, null, 0, List.of(), null, "");
            };
        }

        private static AsyncIndexJobState terminal(AsyncIndexJobState accepted, AsyncIndexState state) {
            Instant at = CLOCK.instant();
            return new AsyncIndexJobState(accepted.jobId(), accepted.projectRoot(), state, at, at, at,
                    "generation-elsewhere", "generation-elsewhere", null, 0, List.of(), null);
        }
    }

    private static final class FaultStore extends AsyncIndexJobStore {
        private final AtomicInteger injected;
        volatile BiPredicate<Path, AsyncIndexJobState> failBeforeSave;
        volatile BiPredicate<Path, AsyncIndexJobState> failAfterSave;
        volatile Predicate<Path> failLoad;

        FaultStore(AtomicInteger injected) {
            this.injected = injected;
            clearFaults();
        }

        void clearFaults() {
            failBeforeSave = (root, state) -> false;
            failAfterSave = (root, state) -> false;
            failLoad = root -> false;
        }

        @Override
        public void save(Path projectRoot, AsyncIndexJobState state) {
            Path root = projectRoot.toAbsolutePath().normalize();
            if (failBeforeSave.test(root, state)) {
                injected.incrementAndGet();
                throw new IllegalStateException("injected save failure before commit");
            }
            super.save(projectRoot, state);
            if (failAfterSave.test(root, state)) {
                injected.incrementAndGet();
                throw new IllegalStateException("injected save failure after commit");
            }
        }

        @Override
        public Optional<AsyncIndexJobState> load(Path projectRoot) {
            if (failLoad.test(projectRoot.toAbsolutePath().normalize())) {
                injected.incrementAndGet();
                throw new IllegalStateException("injected load failure");
            }
            return super.load(projectRoot);
        }
    }

    private static final class CountingLock extends IndexWriterLock {
        private final AtomicInteger injected;
        private final Map<Path, AtomicInteger> attempts = new ConcurrentHashMap<>();
        volatile Predicate<Path> failAcquire = root -> false;

        CountingLock(AtomicInteger injected) {
            this.injected = injected;
        }

        @Override
        public Optional<LockHandle> tryAcquire(Path projectRoot) {
            Path root = projectRoot.toAbsolutePath().normalize();
            attempts.computeIfAbsent(root, key -> new AtomicInteger()).incrementAndGet();
            if (failAcquire.test(root)) {
                injected.incrementAndGet();
                throw new IllegalStateException("injected acquire failure");
            }
            return super.tryAcquire(projectRoot);
        }

        int attempts(Path root) {
            AtomicInteger count = attempts.get(root.toAbsolutePath().normalize());
            return count == null ? 0 : count.get();
        }
    }

    private static final class GatedRunner implements AsyncIndexingCoordinator.OwnedIndexRunner {
        private final Map<String, CountDownLatch> started = new ConcurrentHashMap<>();
        private final Map<String, CountDownLatch> releases = new ConcurrentHashMap<>();
        private final Map<String, Boolean> forces = new ConcurrentHashMap<>();
        private final List<String> runs = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean releaseAll;

        @Override
        public AsyncIndexingCoordinator.IndexResult run(Path projectRoot, boolean force,
                IndexWriterLock.LockHandle owner) {
            String name = projectRoot.getFileName().toString();
            runs.add(name);
            forces.put(name, force);
            latch(started, name).countDown();
            CountDownLatch release = latch(releases, name);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!releaseAll && release.getCount() > 0 && System.nanoTime() < deadline) {
                try {
                    release.await(10, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    // close() interrupts workers; the job keeps its owner until the test releases it.
                }
            }
            return new AsyncIndexingCoordinator.IndexResult("generation-" + name, "generation-" + name,
                    List.of(), null);
        }

        void awaitStarted(Path root) {
            String name = root.getFileName().toString();
            try {
                assertThat(latch(started, name).await(WAIT.toSeconds(), TimeUnit.SECONDS))
                        .as("job for %s started", name).isTrue();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }

        boolean hasStarted(Path root) {
            return latch(started, root.getFileName().toString()).getCount() == 0;
        }

        void release(Path root) {
            latch(releases, root.getFileName().toString()).countDown();
        }

        void releaseAll() {
            releaseAll = true;
            releases.values().forEach(CountDownLatch::countDown);
        }

        boolean force(String name) {
            return forces.get(name);
        }

        List<String> runs() {
            synchronized (runs) {
                return List.copyOf(runs);
            }
        }

        private static CountDownLatch latch(Map<String, CountDownLatch> latches, String name) {
            return latches.computeIfAbsent(name, key -> new CountDownLatch(1));
        }
    }
}
