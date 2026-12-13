package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T027 (FR-012 / SC-011) — Concurrent-read safety.
 *
 * <p>Builds a 100-node / 300-edge {@link InMemoryGraphSnapshot} on the main
 * thread once, then spawns 4 reader threads. Each thread runs a fixed workload
 * (200 iterations × 5 read operations) and computes a result hash. All
 * threads' hashes must match the single-threaded baseline computed on the
 * main thread before launch.
 *
 * <p>The result hash is a simple sum of {@link Object#hashCode()} values so
 * it is deterministic per input id and independent of thread interleaving.
 *
 * <p>Threads start synchronously via {@link CountDownLatch}: all threads block
 * until every thread has registered (ready latch) and the main thread releases
 * the start latch. This maximises concurrent overlap and is the standard
 * pattern for stress tests that want to surface races.
 */
class InMemoryGraphSnapshotConcurrentReadTest {

    private static final int ARTIFACT_COUNT = 100;
    private static final int LINK_COUNT = 300;
    private static final long FIXTURE_SEED = 42L;
    private static final int THREAD_COUNT = 4;
    private static final int ITERATIONS_PER_THREAD = 200;

    /** Shared read-only snapshot built once on the main thread. */
    private static GraphSnapshot snapshot;
    /** ID table for random access during the workload. */
    private static String[] allIds;

    private ExecutorService executor;

    @BeforeAll
    static void buildSnapshot() {
        Random rng = new Random(FIXTURE_SEED);
        InMemoryGraphSnapshot.Builder builder = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("concurrent-test")
                .graphGenerationId("concurrent-test");

        for (int i = 0; i < ARTIFACT_COUNT; i++) {
            builder.addArtifact(MigrationFixtures.artifact("node:" + i));
        }
        for (int i = 0; i < LINK_COUNT; i++) {
            int src = rng.nextInt(ARTIFACT_COUNT);
            int tgt = rng.nextInt(ARTIFACT_COUNT);
            builder.addLink(MigrationFixtures.link("node:" + src, "node:" + tgt, "calls"));
        }
        snapshot = builder.build();

        allIds = new String[ARTIFACT_COUNT];
        for (int i = 0; i < ARTIFACT_COUNT; i++) {
            allIds[i] = "node:" + i;
        }
    }

    @BeforeEach
    void createExecutor() {
        executor = Executors.newFixedThreadPool(THREAD_COUNT);
    }

    @AfterEach
    void shutdownExecutor() throws InterruptedException {
        executor.shutdown();
        executor.awaitTermination(10, TimeUnit.SECONDS);
    }

    /**
     * (a) No exceptions thrown by any reader thread.
     * (b) Each thread's accumulated result hash matches the single-threaded baseline.
     */
    @Test
    void concurrentReadsProduceNoExceptionsAndMatchBaseline() throws Exception {
        // Compute single-threaded baseline on main thread (same workload, same seed).
        long baseline = computeWorkload(new Random(FIXTURE_SEED + 999), ITERATIONS_PER_THREAD);

        CountDownLatch readyLatch = new CountDownLatch(THREAD_COUNT);
        CountDownLatch startLatch = new CountDownLatch(1);

        List<Future<Long>> futures = new ArrayList<>(THREAD_COUNT);
        for (int t = 0; t < THREAD_COUNT; t++) {
            final long threadSeed = FIXTURE_SEED + 999; // same seed per thread → same id sequence → same hash
            futures.add(executor.submit(() -> {
                readyLatch.countDown();
                startLatch.await();
                return computeWorkload(new Random(threadSeed), ITERATIONS_PER_THREAD);
            }));
        }

        // Wait for all threads to be ready, then release.
        assertThat(readyLatch.await(10, TimeUnit.SECONDS))
                .as("All threads should reach ready state within 10 s")
                .isTrue();
        startLatch.countDown();

        // Collect results — Future.get() re-throws any exception from the thread.
        for (Future<Long> f : futures) {
            long threadHash = f.get(30, TimeUnit.SECONDS);
            assertThat(threadHash)
                    .as("Thread result hash must match single-threaded baseline")
                    .isEqualTo(baseline);
        }
    }

    /**
     * Runs the fixed read workload for {@code iterations} iterations using the
     * given {@link Random} for id selection. Returns a deterministic hash of
     * all results. The hash accumulates {@code hashCode()} values so it is
     * purely a function of the data returned by the snapshot, not of thread
     * timing or allocation identity.
     */
    private static long computeWorkload(Random rng, int iterations) {
        long hash = 0;

        for (int i = 0; i < iterations; i++) {
            String id = allIds[rng.nextInt(ARTIFACT_COUNT)];

            // (1) artifact(id)
            hash += snapshot.artifact(id).map(Artifact::hashCode).orElse(0);

            // (2) exists(id)
            hash += snapshot.exists(id) ? 1 : 0;

            // (3) linksFrom(id) — collect to list and hash
            List<Link> fromLinks = new ArrayList<>();
            for (Link l : snapshot.linksFrom(id)) {
                fromLinks.add(l);
            }
            hash += fromLinks.stream().mapToInt(Link::hashCode).sum();

            // (4) neighborsOut(id) — collect and hash
            List<String> out = new ArrayList<>();
            for (String neighbor : snapshot.neighborsOut(id)) {
                out.add(neighbor);
            }
            hash += out.stream().mapToInt(String::hashCode).sum();

            // (5) artifacts() — full iteration hash
            for (Artifact a : snapshot.artifacts()) {
                hash += a.hashCode();
            }
        }

        return hash;
    }
}
