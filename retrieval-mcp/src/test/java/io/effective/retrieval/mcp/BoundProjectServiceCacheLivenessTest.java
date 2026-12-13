package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Feature 443 (SVC-08, FR-001..FR-003): a hand-out record protects its root exactly while its OWNER
 * thread is alive, decided from the stored thread, never by enumerating the JVM's threads.
 *
 * <p>{@code Thread.getAllStackTraces()} omits virtual threads, so the old lookup reported a live
 * virtual holder dead, reaped its record and released the service it was using. The dead-holder cases
 * pin the other half: a record whose owner has ended protects nothing, whatever kind of thread it was.
 */
class BoundProjectServiceCacheLivenessTest {
    private static final Path A = Path.of("/tmp/er-443/a");
    private static final Path B = Path.of("/tmp/er-443/b");
    private static final Path C = Path.of("/tmp/er-443/c");

    private final List<RetrievalService> released = new CopyOnWriteArrayList<>();
    private final List<Path> pinned = new CopyOnWriteArrayList<>();

    private BoundProjectServiceCache cache() {
        return new BoundProjectServiceCache(2, root -> pinned.contains(root), released::add);
    }

    private static Function<Path, RetrievalService> newService() {
        return root -> new RetrievalService();
    }

    private static Path abs(Path p) {
        return p.toAbsolutePath().normalize();
    }

    /** Binds B on {@code builder}'s thread, signals, then stays inside its use until told to finish. */
    private static Thread holdB(Thread.Builder builder, BoundProjectServiceCache cache, RetrievalService[] held,
            CountDownLatch holding, CountDownLatch mayFinish) {
        return builder.start(() -> {
            held[0] = cache.computeIfAbsent(B, newService());
            holding.countDown();
            try {
                mayFinish.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            cache.releaseHandedOut();
        });
    }

    @Test
    void aLiveVirtualHolderProtectsItsRootFromAnotherThreadsDrain() throws Exception {
        BoundProjectServiceCache cache = cache();
        pinned.add(abs(A));
        cache.computeIfAbsent(A, newService());
        RetrievalService[] held = new RetrievalService[1];
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch mayFinish = new CountDownLatch(1);
        Thread holder = holdB(Thread.ofVirtual(), cache, held, holding, mayFinish);
        try {
            assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(holder.isVirtual() && holder.isAlive()).as("sabotage applied: a LIVE virtual holder")
                    .isTrue();

            cache.computeIfAbsent(C, newService()); // evicting bind on this (platform) thread

            assertThat(released).as("a live virtual holder's service is not released underneath it")
                    .doesNotContain(held[0]);
            assertThat(cache.liveKeys()).contains(abs(B));
        } finally {
            mayFinish.countDown();
            holder.join();
        }
    }

    @Test
    void aLivePlatformHolderStillProtectsItsRoot() throws Exception {
        BoundProjectServiceCache cache = cache();
        pinned.add(abs(A));
        cache.computeIfAbsent(A, newService());
        RetrievalService[] held = new RetrievalService[1];
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch mayFinish = new CountDownLatch(1);
        Thread holder = holdB(Thread.ofPlatform(), cache, held, holding, mayFinish);
        try {
            assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

            cache.computeIfAbsent(C, newService());

            assertThat(released).doesNotContain(held[0]);
        } finally {
            mayFinish.countDown();
            holder.join();
        }
    }

    @Test
    void aLiveVirtualHolderThatReleasedItsRecordNoLongerProtects() throws Exception {
        // Release, not liveness, ends protection: the holder stays alive and idle after its finally.
        BoundProjectServiceCache cache = cache();
        pinned.add(abs(A));
        cache.computeIfAbsent(A, newService());
        RetrievalService[] held = new RetrievalService[1];
        CountDownLatch released = new CountDownLatch(1);
        CountDownLatch mayExit = new CountDownLatch(1);
        Thread holder = Thread.ofVirtual().start(() -> {
            held[0] = cache.computeIfAbsent(B, newService());
            cache.releaseHandedOut();
            released.countDown();
            try {
                mayExit.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            assertThat(released.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(holder.isAlive()).as("sabotage applied: the holder is still alive").isTrue();

            cache.computeIfAbsent(C, newService());

            assertThat(this.released).as("a released record protects nothing").containsExactly(held[0]);
        } finally {
            mayExit.countDown();
            holder.join();
        }
    }

    @Test
    void aDeadPlatformHoldersRecordIsReapedAndItsRootIsEvictable() throws Exception {
        assertDeadHolderIsReaped(Thread.ofPlatform());
    }

    @Test
    void aDeadVirtualHoldersRecordIsReapedAndItsRootIsEvictable() throws Exception {
        assertDeadHolderIsReaped(Thread.ofVirtual());
    }

    private void assertDeadHolderIsReaped(Thread.Builder builder) throws Exception {
        BoundProjectServiceCache cache = cache();
        pinned.add(abs(A));
        cache.computeIfAbsent(A, newService());
        RetrievalService[] held = new RetrievalService[1];
        // The holder binds B and ENDS without releasing its record: only liveness can free B.
        Thread holder = builder.start(() -> held[0] = cache.computeIfAbsent(B, newService()));
        holder.join();
        assertThat(holder.isAlive()).as("sabotage applied: the holder has ended").isFalse();

        cache.computeIfAbsent(C, newService());

        assertThat(released).as("a record whose owner has died protects nothing").containsExactly(held[0]);
        assertThat(cache.liveKeys()).containsExactlyInAnyOrder(abs(A), abs(C));
    }
}
