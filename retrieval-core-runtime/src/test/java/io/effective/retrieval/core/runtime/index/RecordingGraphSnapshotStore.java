package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Feature 502: a real {@link GraphSnapshotStore} that counts {@code load} calls, hands the last snapshot it
 * was asked to save to the test exactly once ({@link #takeLastSaved()} clears its own reference, so the
 * store itself never retains it), and can park a save on a latch so a test can observe an in-flight run.
 */
public final class RecordingGraphSnapshotStore extends GraphSnapshotStore {

    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicInteger bodyReuses = new AtomicInteger();
    /** Set while {@code super.saveReusingBody} runs, whose cold-store fallback calls {@link #save}: record once. */
    private final ThreadLocal<Boolean> insideReuse = ThreadLocal.withInitial(() -> false);
    private final AtomicReference<GraphSnapshot> lastSaved = new AtomicReference<>();
    private volatile CountDownLatch saveEntered;
    private volatile CountDownLatch saveRelease;
    private volatile RuntimeException loadFailure;

    @Override
    public GraphSnapshot load(Path file) {
        loads.incrementAndGet();
        RuntimeException failure = loadFailure;
        if (failure != null) {
            throw failure;
        }
        return super.load(file);
    }

    @Override
    public void save(Path file, GraphSnapshot snapshot) {
        if (!insideReuse.get()) {
            record(snapshot);
        }
        super.save(file, snapshot);
    }

    @Override
    public boolean saveReusingBody(Path file, GraphSnapshot snapshot) {
        record(snapshot);
        insideReuse.set(true);
        try {
            boolean reused = super.saveReusingBody(file, snapshot);
            if (reused) {
                bodyReuses.incrementAndGet();
            }
            return reused;
        } finally {
            insideReuse.set(false);
        }
    }

    private void record(GraphSnapshot snapshot) {
        lastSaved.set(snapshot);
        CountDownLatch release = saveRelease;
        if (release != null) {
            saveEntered.countDown();
            try {
                if (!release.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("parked save was never released");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }
    }

    public int loads() {
        return loads.get();
    }

    /** Saves that reused the previous body member (lever A), as opposed to a full canonical save. */
    public int bodyReuses() {
        return bodyReuses.get();
    }

    /** Returns the last saved snapshot and drops this store's reference to it. */
    public GraphSnapshot takeLastSaved() {
        return lastSaved.getAndSet(null);
    }

    /** From now on {@code load} throws {@code failure} (after counting the call). */
    public void failLoadsWith(RuntimeException failure) {
        loadFailure = failure;
    }

    /** Parks the next save until {@link #releaseSave()}; returns a latch that opens once it is parked. */
    public CountDownLatch parkNextSave() {
        saveEntered = new CountDownLatch(1);
        saveRelease = new CountDownLatch(1);
        return saveEntered;
    }

    public void releaseSave() {
        CountDownLatch release = saveRelease;
        saveRelease = null;
        release.countDown();
    }
}
