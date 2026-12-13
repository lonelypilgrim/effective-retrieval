package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public class AsyncIndexingCoordinator implements AutoCloseable {
    private static final String QUEUED_BEFORE_PUBLICATION = "queued";
    private static final Set<AsyncIndexState> RETRYABLE_QUEUED_STATES = EnumSet.of(
            AsyncIndexState.ACCEPTED, AsyncIndexState.RUNNING, AsyncIndexState.STALE_LOCK);
    private final AsyncIndexJobStore store;
    private final IndexWriterLock writerLock;
    private final OwnedIndexRunner runner;
    private final Clock clock;
    private final int maxConcurrentJobs;
    private final ManifestFreshnessProbe manifestFreshnessProbe;
    private final ExecutorService executor;
    private final Map<Path, RunningJob> running = new LinkedHashMap<>();
    // Feature 437: entries are updated in place and leave only after dispatch, verified retirement or close.
    private final LinkedList<QueuedJob> queued = new LinkedList<>();
    private boolean closed;

    /**
     * Existing 5-arg constructor (test/embedded wiring): the {@link ManifestFreshnessProbe} defaults to
     * {@link ManifestFreshnessProbe#NONE} so the pre-feature-248 STALE_LOCK behavior is preserved (no
     * recovery without an explicitly wired manifest probe).
     */
    public AsyncIndexingCoordinator(
            AsyncIndexJobStore store,
            IndexWriterLock writerLock,
            IndexRunner runner,
            Clock clock,
            int maxConcurrentJobs
    ) {
        this(store, writerLock, runner, clock, maxConcurrentJobs, ManifestFreshnessProbe.NONE);
    }

    /**
     * Feature 248: full constructor wiring the {@link ManifestFreshnessProbe} the {@code status()} recovery
     * branch consults to auto-recover a persisted STALE_LOCK / dead-RUNNING from a FRESH on-disk manifest.
     * Production ({@code McpRetrievalFacade.withRuntimeFactory}) wires the real
     * {@link ManifestFreshnessProbe#manifestBacked()} so the sticky recovery actually persists (FR-013).
     */
    public AsyncIndexingCoordinator(
            AsyncIndexJobStore store,
            IndexWriterLock writerLock,
            IndexRunner runner,
            Clock clock,
            int maxConcurrentJobs,
            ManifestFreshnessProbe manifestFreshnessProbe
    ) {
        this(store, writerLock, adapt(runner), clock, maxConcurrentJobs, manifestFreshnessProbe);
    }

    private static OwnedIndexRunner adapt(IndexRunner runner) {
        java.util.Objects.requireNonNull(runner, "runner");
        return (root, force, owner) -> runner.run(root, force);
    }

    public AsyncIndexingCoordinator(
            AsyncIndexJobStore store,
            IndexWriterLock writerLock,
            OwnedIndexRunner runner,
            Clock clock,
            int maxConcurrentJobs,
            ManifestFreshnessProbe manifestFreshnessProbe
    ) {
        this.store = java.util.Objects.requireNonNull(store, "store");
        this.writerLock = java.util.Objects.requireNonNull(writerLock, "writerLock");
        this.runner = java.util.Objects.requireNonNull(runner, "runner");
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.maxConcurrentJobs = Math.max(1, maxConcurrentJobs);
        this.manifestFreshnessProbe = manifestFreshnessProbe == null
                ? ManifestFreshnessProbe.NONE : manifestFreshnessProbe;
        this.executor = Executors.newFixedThreadPool(this.maxConcurrentJobs, task -> {
            Thread thread = new Thread(task, "effective-retrieval-async-index");
            thread.setDaemon(true);
            return thread;
        });
    }

    public synchronized AsyncIndexJobState submit(Path projectRoot, boolean force, int freshnessTtlSeconds) {
        if (closed) {
            throw new IllegalStateException("Indexing coordinator is closed.");
        }
        Path root = normalize(projectRoot);
        if (freshnessTtlSeconds < 0 || freshnessTtlSeconds > 86_400) {
            Optional<AsyncIndexJobState> stored = store.load(root);
            if (stored.isPresent() && usableGeneration(stored.get())) {
                var candidate = stored.get();
                var reused = tryReuse(root, candidate, List.of(diagnostic("index.invalid_freshness_ttl",
                        DiagnosticSeverity.WARN, "freshnessTtlSeconds must be between 0 and 86400.",
                        candidate.artifactGenerationId())), false);
                if (reused.isPresent()) {
                    return reused.get();
                }
            }
            return notIndexed(root, "index.invalid_freshness_ttl", "freshnessTtlSeconds must be between 0 and 86400.");
        }
        RunningJob existing = running.get(root);
        if (existing != null) {
            return existing.state().withDiagnostics(List.of(diagnostic("index.duplicate_writer", DiagnosticSeverity.WARN,
                    "Indexing is already running for this project.", existing.state().artifactGenerationId())));
        }
        if (pending(root).isPresent()) {
            return resubmitPending(root);
        }
        Optional<AsyncIndexJobState> stored = store.load(root);
        if (!force && stored.isPresent() && freshEnough(stored.get(), freshnessTtlSeconds)) {
            var reused = tryReuse(root, stored.get(), List.of(), true);
            if (reused.isPresent()) {
                return reused.get();
            }
        }
        if (running.size() >= maxConcurrentJobs) {
            var reservation = writerLock.tryAcquire(root);
            if (reservation.isEmpty()) {
                return foreignWriter(root);
            }
            try (var ignored = reservation.get()) {
                AsyncIndexJobState accepted = accepted(root, queued.size() + 1);
                store.save(root, accepted);
                queued.addLast(new QueuedJob(root, accepted, force));
                return accepted;
            }
        }
        Optional<IndexWriterLock.LockHandle> handle = writerLock.tryAcquire(root);
        if (handle.isEmpty()) {
            return foreignWriter(root);
        }
        return start(root, force, handle.get(), () -> running(root, stored.orElse(null)));
    }

    public synchronized AsyncIndexJobState status(Path projectRoot) {
        Path root = normalize(projectRoot);
        if (GenerationPublication.snapshotRecoveryPending(root)) {
            return pendingSnapshot(root);
        }
        RunningJob current = running.get(root);
        if (current != null) {
            return withCurrentElapsedTime(current.state());
        }
        Optional<QueuedJob> pending = pending(root);
        if (pending.isPresent()) {
            return withCurrentElapsedTime(pending.get().liveState());
        }
        Optional<AsyncIndexJobState> stored = store.load(root);
        if (stored.isPresent()
                && (stored.get().state() == AsyncIndexState.RUNNING
                || stored.get().state() == AsyncIndexState.ACCEPTED)) {
            // Feature 248 (FR-003): a dead-RUNNING/ACCEPTED with no live job + free lock + FRESH manifest
            // recovers directly to REUSED (never mints a transient STALE_LOCK a FRESH manifest would
            // immediately recover). Otherwise fall through to the existing STALE_LOCK/foreign-writer path.
            Optional<AsyncIndexJobState> recovered = tryRecover(root, stored.get());
            if (recovered.isPresent()) {
                return recovered.get();
            }
            return staleOrForeignWriter(root, stored.get());
        }
        // Feature 248 (FR-002/FR-008): a persisted STALE_LOCK falls through here and is returned verbatim
        // today. Add the MANDATORY lock probe (NONE existed on this path) + manifest-FRESH gate: a free
        // writer lock AND a FRESH manifest auto-recover it to a PERSISTED REUSED (sticky, FR-004). A HELD
        // lock returns the existing STALE_LOCK verbatim — no recovery, no reclassification (C6a / INV-8).
        if (stored.isPresent() && stored.get().state() == AsyncIndexState.STALE_LOCK) {
            Optional<AsyncIndexJobState> recovered = tryRecover(root, stored.get());
            if (recovered.isPresent()) {
                return recovered.get();
            }
        }
        return stored.orElseGet(() -> notIndexed(root, "index.not_indexed", "No usable stored index exists."));
    }

    /**
     * Feature 248: attempts to auto-recover a persisted non-terminal record ({@code stored}) from a complete
     * on-disk manifest. Recovers ONLY when (a) the writer lock is FREE (probe acquire + immediate release,
     * mirroring {@link #staleOrForeignWriter}) AND (b) {@link ManifestFreshnessProbe} reports a FRESH
     * manifest generation. On success it PERSISTS and returns the recovered REUSED record (sticky). Returns
     * {@link Optional#empty()} when the lock is held or the manifest is not FRESH (caller keeps the existing
     * STALE_LOCK / foreign-writer behavior — never promote away from a genuinely in-progress rebuild).
     */
    private Optional<AsyncIndexJobState> tryRecover(Path root, AsyncIndexJobState stored) {
        Optional<IndexWriterLock.LockHandle> handle = writerLock.tryAcquire(root);
        if (handle.isEmpty()) {
            return Optional.empty();
        }
        try (var ignored = handle.get()) {
            if (GenerationPublication.snapshotRecoveryPending(root)) {
                return Optional.of(pendingSnapshot(root));
            }
            var latest = store.load(root);
            if (latest.filter(stored::equals).isEmpty()) {
                return latest;
            }
            if (!publicationAdvancedAfterJobStart(root, stored)) {
                return Optional.empty();
            }
            Optional<String> manifestGeneration = manifestFreshnessProbe.freshGeneration(root);
            if (manifestGeneration.isEmpty()) {
                return Optional.empty();
            }
            AsyncIndexJobState recovered = recovered(root, stored, manifestGeneration.get());
            store.save(root, recovered);
            return Optional.of(recovered);
        }
    }

    public static boolean publicationAdvancedAfterJobStart(Path root, AsyncIndexJobState job) {
        String startingEpoch = job.startingPublicationEpoch();
        return startingEpoch == null || !QUEUED_BEFORE_PUBLICATION.equals(startingEpoch)
                && !startingEpoch.equals(publicationEpoch(root));
    }

    private static String publicationEpoch(Path root) {
        return java.util.Objects.requireNonNullElse(GenerationPublication.inspect(root).epoch(), "");
    }

    private Optional<AsyncIndexJobState> tryReuse(Path root, AsyncIndexJobState candidate,
            List<Diagnostic> diagnostics, boolean persist) {
        var handle = writerLock.tryAcquire(root);
        if (handle.isEmpty()) {
            return Optional.empty();
        }
        try (var ignored = handle.get()) {
            if (store.load(root).filter(candidate::equals).isEmpty()) {
                return Optional.empty();
            }
            // The NONE seam is only for embedded coordinators without a persisted index.
            boolean verified = manifestFreshnessProbe == ManifestFreshnessProbe.NONE
                    && !java.nio.file.Files.exists(IndexingCoordinator.manifestPath(root))
                    && !GenerationPublication.hasReceipt(root)
                    || manifestFreshnessProbe.eligibleReuseGeneration(root)
                            .filter(id -> id.equals(candidate.artifactGenerationId())
                                    && id.equals(candidate.graphGenerationId())).isPresent();
            if (!verified) {
                return Optional.empty();
            }
            var result = reused(root, candidate, diagnostics);
            if (persist) {
                store.save(root, result);
            }
            return Optional.of(result);
        }
    }

    private AsyncIndexJobState start(Path root, boolean force, IndexWriterLock.LockHandle owner,
                                     Supplier<AsyncIndexJobState> stateFactory) {
        boolean dispatched = false;
        try {
            AsyncIndexJobState state = stateFactory.get();
            if (state == null) {
                return null;
            }
            store.save(root, state);
            RunningJob job = new RunningJob(root, state, owner, force, new AtomicBoolean());
            running.put(root, job);
            executor.execute(() -> runJob(job));
            dispatched = true;
            return state;
        } finally {
            if (!dispatched) {
                running.remove(root);
                owner.close();
            }
        }
    }

    private void runJob(RunningJob active) {
        synchronized (this) {
            if (closed) {
                return;
            }
            active.started().set(true);
        }
        Path root = active.root();
        try {
            IndexResult result = runner.run(root, active.force(), active.handle());
            AsyncIndexJobState succeeded = new AsyncIndexJobState(active.state().jobId(), root.toString(),
                    result.refreshSucceeded() ? AsyncIndexState.SUCCEEDED : AsyncIndexState.FAILED,
                    active.state().requestedAt(), active.state().startedAt(), now(),
                    result.artifactGenerationId(), result.graphGenerationId(), null, 0, result.diagnostics(),
                    result.validationSummary());
            store.save(root, succeeded);
        } catch (RuntimeException ex) {
            AsyncIndexJobState failed = new AsyncIndexJobState(active.state().jobId(), root.toString(),
                    AsyncIndexState.FAILED, active.state().requestedAt(), active.state().startedAt(), now(),
                    active.state().artifactGenerationId(), active.state().graphGenerationId(), null, 0,
                    ex instanceof IndexAttemptFailure failure ? failure.diagnostics()
                            : List.of(jobFailedDiagnostic(ex)), null);
            store.save(root, failed);
        } finally {
            try {
                active.handle().close();
            } finally {
                synchronized (this) {
                    running.remove(root, active);
                    if (!closed) {
                        startNextIfPossible();
                    }
                }
            }
        }
    }

    /**
     * Feature 437: an explicit resubmission of a root that is already queued retries scheduling its ORIGINAL
     * job with one bounded pass over the whole queue. The queued force intent wins; no replacement job is
     * admitted in this call, even when the pass retires the entry.
     */
    private AsyncIndexJobState resubmitPending(Path root) {
        startNextIfPossible();
        RunningJob promoted = running.get(root);
        if (promoted != null) {
            return promoted.state();
        }
        Optional<QueuedJob> stillQueued = pending(root);
        if (stillQueued.isEmpty()) {
            return status(root);
        }
        List<Diagnostic> diagnostics = new ArrayList<>(stillQueued.get().liveState().diagnostics());
        diagnostics.add(diagnostic("index.duplicate_writer", DiagnosticSeverity.WARN,
                "Indexing is already queued for this project.", null));
        return stillQueued.get().liveState().withDiagnostics(diagnostics);
    }

    /**
     * Feature 437: one bounded pass in queue order. Each entry is attempted at most once; an entry leaves the
     * queue only after it is dispatched or its durable record proves it superseded. A busy or failing entry
     * keeps its place and identity and gains the live retry warning, and later healthy entries may still use
     * the free slots. Runs under this monitor, so a dispatched runner cannot start before the pass ends.
     */
    private void startNextIfPossible() {
        ListIterator<QueuedJob> entries = queued.listIterator();
        while (running.size() < maxConcurrentJobs && entries.hasNext()) {
            QueuedJob next = entries.next();
            switch (promote(next)) {
                case DISPATCHED, RETIRED -> entries.remove();
                case DEFERRED -> entries.set(next.retryRequired());
            }
        }
        refreshQueuePositions();
    }

    private Promotion promote(QueuedJob next) {
        try {
            Optional<IndexWriterLock.LockHandle> handle = writerLock.tryAcquire(next.root());
            if (handle.isEmpty()) {
                return Promotion.DEFERRED;
            }
            // start() closes the owner on every path that does not dispatch, including a thrown failure.
            AsyncIndexJobState started = start(next.root(), next.force(), handle.get(), () -> promotedState(next));
            return started == null ? Promotion.RETIRED : Promotion.DISPATCHED;
        } catch (RuntimeException ex) {
            return Promotion.DEFERRED;
        }
    }

    /**
     * Read while owning the root: same-jobId ACCEPTED/RUNNING/STALE_LOCK is this job's unfinished attempt and
     * may run again; anything else (absent, another job, or this job already completed) retires the entry.
     * Each attempt captures the CURRENT publication epoch, not the epoch of an earlier failed attempt.
     */
    private AsyncIndexJobState promotedState(QueuedJob next) {
        AsyncIndexJobState stored = store.load(next.root()).orElse(null);
        if (stored == null || !next.state().jobId().equals(stored.jobId())
                || !RETRYABLE_QUEUED_STATES.contains(stored.state())) {
            return null;
        }
        return new AsyncIndexJobState(next.state().jobId(), next.root().toString(),
                AsyncIndexState.RUNNING, next.state().requestedAt(), now(), null, stored.artifactGenerationId(),
                stored.graphGenerationId(), null, 0, List.of(), null, publicationEpoch(next.root()));
    }

    /**
     * Feature 437: renumbers live positions in place before any I/O, then persists each position only into a
     * matching durable ACCEPTED record, rewriting that loaded record rather than the live snapshot. A busy root
     * or failed write marks only that entry; the rest of the queue is untouched. The live retry warning never
     * reaches disk.
     */
    private void refreshQueuePositions() {
        int position = 1;
        ListIterator<QueuedJob> entries = queued.listIterator();
        while (entries.hasNext()) {
            QueuedJob job = entries.next().withQueuePosition(position++);
            entries.set(persistQueuePosition(job) ? job : job.retryRequired());
        }
    }

    private boolean persistQueuePosition(QueuedJob job) {
        try {
            Optional<IndexWriterLock.LockHandle> reservation = writerLock.tryAcquire(job.root());
            if (reservation.isEmpty()) {
                return false;
            }
            try (var ignored = reservation.get()) {
                store.load(job.root()).filter(prior -> job.state().jobId().equals(prior.jobId())
                                && prior.state() == AsyncIndexState.ACCEPTED)
                        .ifPresent(prior -> store.save(job.root(), prior.withQueuePosition(job.state().queuePosition())));
            }
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private Optional<QueuedJob> pending(Path root) {
        return queued.stream().filter(job -> job.root().equals(root)).findFirst();
    }

    private static Diagnostic queueRetryDiagnostic(AsyncIndexJobState state) {
        return new Diagnostic(IndexDiagnosticCodes.QUEUE_RETRY_REQUIRED, DiagnosticSeverity.WARN,
                "This queued indexing job could not be scheduled or its queue position could not be saved; "
                        + "it is still queued with its original job id.",
                List.of(), null, List.of(),
                "After the persistence failure is fixed or the other writer finishes, retry with "
                        + "manage_project_index action=reindex for the same projectRoot.",
                state.artifactGenerationId() == null ? "not-indexed" : state.artifactGenerationId(),
                "async-indexing-coordinator");
    }

    private AsyncIndexJobState accepted(Path root, int queuePosition) {
        return new AsyncIndexJobState(jobId(), root.toString(), AsyncIndexState.ACCEPTED, now(), null, null,
                null, null, queuePosition, 0, List.of(), null, QUEUED_BEFORE_PUBLICATION);
    }

    private AsyncIndexJobState running(Path root, AsyncIndexJobState prior) {
        String artifactGenerationId = prior == null ? null : prior.artifactGenerationId();
        String graphGenerationId = prior == null ? null : prior.graphGenerationId();
        return new AsyncIndexJobState(jobId(), root.toString(), AsyncIndexState.RUNNING, now(), now(), null,
                artifactGenerationId, graphGenerationId, null, 0, List.of(),
                prior == null ? null : prior.validationSummary(), publicationEpoch(root));
    }

    private AsyncIndexJobState foreignWriter(Path root) {
        return new AsyncIndexJobState(null, root.toString(), AsyncIndexState.RUNNING, now(), null, null,
                null, null, null, 0,
                List.of(diagnostic("index.duplicate_writer", DiagnosticSeverity.WARN,
                        "A CLI or other MCP process is already indexing this project.", null)), null);
    }

    private AsyncIndexJobState notIndexed(Path root, String code, String message) {
        return new AsyncIndexJobState(null, root.toString(), AsyncIndexState.NOT_INDEXED, now(), null, null,
                null, null, null, 0,
                List.of(diagnostic(code, DiagnosticSeverity.WARN, message, null)), null);
    }

    private AsyncIndexJobState pendingSnapshot(Path root) {
        return notIndexed(root, "index.publication_incomplete", "Snapshot publication requires a writer retry.");
    }

    private AsyncIndexJobState staleOrForeignWriter(Path root, AsyncIndexJobState stored) {
        if (GenerationPublication.snapshotRecoveryPending(root)) {
            return pendingSnapshot(root);
        }
        Optional<IndexWriterLock.LockHandle> handle = writerLock.tryAcquire(root);
        if (handle.isEmpty()) {
            return foreignWriter(root);
        }
        try (var ignored = handle.get()) {
            if (GenerationPublication.snapshotRecoveryPending(root)) {
                return pendingSnapshot(root);
            }
            var latest = store.load(root);
            if (latest.filter(stored::equals).isEmpty()) {
                return latest.orElseGet(() -> notIndexed(root, "index.not_indexed", "No recorded job exists."));
            }
            AsyncIndexJobState stale = new AsyncIndexJobState(stored.jobId(), root.toString(), AsyncIndexState.STALE_LOCK,
                    stored.requestedAt(), stored.startedAt(), now(), stored.artifactGenerationId(),
                    stored.graphGenerationId(), null, 0,
                    List.of(diagnostic(IndexDiagnosticCodes.STALE_LOCK, DiagnosticSeverity.WARN,
                            "A previously recorded indexing job is no longer running.", stored.artifactGenerationId())),
                    stored.validationSummary(), stored.startingPublicationEpoch());
            store.save(root, stale);
            return stale;
        }
    }

    private AsyncIndexJobState reused(Path root, AsyncIndexJobState stored, List<Diagnostic> diagnostics) {
        return new AsyncIndexJobState(stored.jobId(), root.toString(), AsyncIndexState.REUSED, now(),
                stored.startedAt(), now(), stored.artifactGenerationId(), stored.graphGenerationId(), null, 0,
                diagnostics, stored.validationSummary());
    }

    /**
     * Feature 248 (FR-002/FR-005, C1/C12): the recovered terminal REUSED record. Mirrors {@link #reused}
     * but substitutes the MANIFEST generation for BOTH artifact + graph generation (INV-2 — served gen ==
     * manifest gen; never the stale record's recorded generation) and attaches the single
     * {@link IndexDiagnosticCodes#STALE_LOCK_RECOVERED} WARN. {@code completedAt = now()}; the
     * {@code validationSummary} is carried verbatim from the stored record (FR-015 / M-3 accepted
     * asymmetry — the probe returns minimal info and does not repopulate the summary from the manifest;
     * pinned to the stored value in tests so the asymmetry is intentional).
     */
    private AsyncIndexJobState recovered(Path root, AsyncIndexJobState stored, String manifestGeneration) {
        Diagnostic recoveryDiagnostic = diagnostic(IndexDiagnosticCodes.STALE_LOCK_RECOVERED,
                DiagnosticSeverity.WARN,
                "A previously recorded non-terminal indexing job was recovered from a complete on-disk "
                        + "index snapshot (generation " + manifestGeneration + "); the snapshot is served "
                        + "as FRESH.",
                manifestGeneration);
        return new AsyncIndexJobState(stored.jobId(), root.toString(), AsyncIndexState.REUSED,
                stored.requestedAt(), stored.startedAt(), now(), manifestGeneration, manifestGeneration, null, 0,
                List.of(recoveryDiagnostic), stored.validationSummary());
    }

    private boolean freshEnough(AsyncIndexJobState state, int ttlSeconds) {
        if (!usableGeneration(state) || state.completedAt() == null) {
            return false;
        }
        return Duration.between(state.completedAt(), now()).getSeconds() <= ttlSeconds;
    }

    private boolean usableGeneration(AsyncIndexJobState state) {
        return state.state() == AsyncIndexState.SUCCEEDED || state.state() == AsyncIndexState.REUSED;
    }

    private AsyncIndexJobState withCurrentElapsedTime(AsyncIndexJobState state) {
        Instant stateStart = state.state() == AsyncIndexState.RUNNING && state.startedAt() != null
                ? state.startedAt()
                : state.requestedAt();
        if (stateStart == null) {
            return state;
        }
        return state.withTimeInStateSeconds(Duration.between(stateStart, now()).getSeconds());
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId) {
        return coordinatorDiagnostic(code, severity, message, generationId);
    }

    /**
     * Feature 532: the {@code index.job_failed} ERROR a runner's unexpected {@link RuntimeException} becomes. One
     * factory, so the reindex child reports exactly what this coordinator records for the same failure.
     */
    public static Diagnostic jobFailedDiagnostic(RuntimeException failure) {
        return coordinatorDiagnostic("index.job_failed", DiagnosticSeverity.ERROR,
                "Background indexing failed: " + failure.getClass().getSimpleName(), null);
    }

    private static Diagnostic coordinatorDiagnostic(String code, DiagnosticSeverity severity, String message,
            String generationId) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Poll index_status or retry index_project after the active writer finishes.",
                generationId == null ? "not-indexed" : generationId, "async-indexing-coordinator");
    }

    private Instant now() {
        return Instant.now(clock);
    }

    private String jobId() {
        return "index-job-" + UUID.randomUUID();
    }

    private Path normalize(Path projectRoot) {
        return projectRoot.toAbsolutePath().normalize();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        queued.clear();
        executor.shutdownNow();
        running.values().removeIf(job -> {
            if (job.started().get()) {
                return false;
            }
            job.handle().close();
            return true;
        });
    }

    public interface IndexRunner {
        IndexResult run(Path projectRoot, boolean force);
    }

    public interface OwnedIndexRunner {
        IndexResult run(Path projectRoot, boolean force, IndexWriterLock.LockHandle owner);
    }

    public record IndexResult(
            String artifactGenerationId,
            String graphGenerationId,
            List<Diagnostic> diagnostics,
            IndexingValidationSummary validationSummary,
            boolean refreshSucceeded
    ) {
        public IndexResult(String artifactGenerationId, String graphGenerationId, List<Diagnostic> diagnostics,
                IndexingValidationSummary validationSummary) {
            this(artifactGenerationId, graphGenerationId, diagnostics, validationSummary, true);
        }

        public IndexResult {
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }

    private record RunningJob(Path root, AsyncIndexJobState state, IndexWriterLock.LockHandle handle, boolean force,
                              AtomicBoolean started) {
    }

    private enum Promotion { DISPATCHED, RETIRED, DEFERRED }

    /** {@code state} is the persistable record; {@link #liveState()} adds the in-memory retry warning. */
    private record QueuedJob(Path root, AsyncIndexJobState state, boolean force, boolean retry) {
        QueuedJob(Path root, AsyncIndexJobState state, boolean force) {
            this(root, state, force, false);
        }

        QueuedJob retryRequired() {
            return new QueuedJob(root, state, force, true);
        }

        QueuedJob withQueuePosition(int position) {
            return new QueuedJob(root, state.withQueuePosition(position), force, retry);
        }

        AsyncIndexJobState liveState() {
            if (!retry) {
                return state;
            }
            List<Diagnostic> diagnostics = new ArrayList<>(state.diagnostics());
            diagnostics.add(queueRetryDiagnostic(state));
            return state.withDiagnostics(diagnostics);
        }
    }
}
