package io.effective.retrieval.core.runtime.index;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Feature 438 test support (shipped in the runtime test-jar for MCP tests): a writer thread that performs
 * real no-op publication transitions — {@code beginChecking} (COMPLETE→CHECKING) and {@code completeCheck}
 * (CHECKING→COMPLETE), alternately — against an indexed root, paced by the consumer under test.
 *
 * <p>Pacing contract. The consumer calls {@link #callCompleted()} after each OUTER call (never inside one),
 * and {@link #awaitCaughtUp(Duration)} only between batches of calls and once after the last batch. The
 * writer coalesces to the latest completed-call count it observes and performs ONE transition per
 * observation. So at most one transition can still be landing from an earlier observation while the next
 * is made: any single consumer call — and every inspection inside it — sees at most two receipt changes,
 * which the inspection's three-round confirmation budget absorbs. Catch-up guarantees progress: after a
 * final {@code awaitCaughtUp}, {@link #transitions()} is at least the number of catch-up points.
 *
 * <p>{@link #close()} stops the thread, leaves a COMPLETE receipt (completing an open check) and rethrows
 * any writer failure, so a writer that silently stopped cannot make a consumer test vacuously green.
 */
public final class PacedNoOpReceiptWriter implements AutoCloseable {
    private final Path root;
    private final Path workspace;
    private final Runnable beforeTransition;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final Thread thread;
    private long completedCalls;
    private long processedCalls;
    private long transitions;
    private boolean stopping;
    private Throwable failure;
    private GenerationPublication.Receipt openCheck;

    public PacedNoOpReceiptWriter(Path root) {
        this(root, () -> { });
    }

    PacedNoOpReceiptWriter(Path root, Runnable beforeTransition) {
        this.root = root;
        this.workspace = IndexingCoordinator.workspacePath(root);
        this.beforeTransition = beforeTransition;
        if (!GenerationPublication.inspect(root).reusable()) {
            throw new IllegalStateException("paced writer needs a reusable COMPLETE publication at " + root);
        }
        this.thread = new Thread(this::run, "paced-noop-receipt-writer");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /** Signals that one outer consumer call finished. */
    public void callCompleted() {
        lock.lock();
        try {
            completedCalls++;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** Waits until the writer has processed every call completed so far; fails the test on timeout. */
    public void awaitCaughtUp(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        lock.lock();
        try {
            long target = completedCalls;
            while (processedCalls < target && failure == null) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("paced writer did not catch up to call " + target + " (processed "
                            + processedCalls + ")");
                }
                changed.awaitNanos(remaining);
            }
            rethrowFailure();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for the paced writer", ex);
        } finally {
            lock.unlock();
        }
    }

    public long transitions() {
        lock.lock();
        try {
            return transitions;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            stopping = true;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
        try {
            thread.join(TimeUnit.SECONDS.toMillis(10));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive()) {
            throw new AssertionError("paced writer did not stop");
        }
        lock.lock();
        try {
            // The writer's own failure first: completing a check it left open could fail too and mask it.
            rethrowFailure();
        } finally {
            lock.unlock();
        }
        if (openCheck != null) {
            GenerationPublication.completeCheck(workspace, openCheck);
            openCheck = null;
        }
    }

    private void run() {
        try {
            while (true) {
                long observed;
                lock.lock();
                try {
                    while (!stopping && completedCalls == processedCalls) {
                        changed.await();
                    }
                    if (stopping) {
                        return;
                    }
                    observed = completedCalls;
                } finally {
                    lock.unlock();
                }
                beforeTransition.run();
                transition();
                lock.lock();
                try {
                    processedCalls = observed;
                    transitions++;
                    changed.signalAll();
                } finally {
                    lock.unlock();
                }
            }
        } catch (Throwable t) {
            lock.lock();
            try {
                failure = t;
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    private void transition() {
        if (openCheck == null) {
            // Re-inspect for the CURRENT reusable COMPLETE: beginChecking rejects a stale attempt epoch.
            GenerationPublication.Receipt checking =
                    GenerationPublication.beginChecking(workspace, GenerationPublication.inspect(root));
            if (checking == null) {
                throw new IllegalStateException("publication at " + root + " is no longer reusable");
            }
            openCheck = checking;
        } else {
            GenerationPublication.completeCheck(workspace, openCheck);
            openCheck = null;
        }
    }

    private void rethrowFailure() {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure != null) {
            throw new IllegalStateException(failure);
        }
    }
}
