package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T028 (SC-001 measurement + SC-002 assertion pair).
 *
 * <p>This class contains two test methods:
 * <ol>
 *   <li>{@link #measureBaseline()} — {@link Disabled} one-shot measurement that
 *       loads the M-0 fixture and records measured numbers. Run explicitly via
 *       {@code -Dtest=GraphSnapshotInterfaceMemoryTest#measureBaseline}.</li>
 *   <li>{@link #assertNoRegression()} — {@link Tag}("stress") assertion gate
 *       excluded from default verify. Asserts peak heap delta and wall-clock
 *       stay within ±10% of post-054 baselines captured in T001 (SC-002).</li>
 * </ol>
 *
 * <p>Post-054 baselines (T001, 2026-05-27, 30K artifacts / 60K links fixture):
 * <ul>
 *   <li>Peak heap delta during load: 216 MB → 10% ceiling = 238 MB</li>
 *   <li>Load + traversal wall-clock: 993 ms → 150% ceiling = 1490 ms</li>
 * </ul>
 *
 * <p>Fixture: ~30 000 artifacts + ~60 000 links (same synthetic shape as
 * {@link M0Post054BaselineMeasurementTest}). Both tests generate the fixture
 * in-process rather than reading a checked-in file — consistent with 054's
 * measurement approach.
 *
 * <p>The {@code assertNoRegression} method is tagged {@code @Tag("stress")}
 * (method-level) and excluded from default {@code ./mvnw verify} via
 * {@code <excludedGroups>stress</excludedGroups>} in
 * {@code retrieval-graph-snapshot/pom.xml} (Surefire 3.5.2 quirk: excludedGroups
 * applies to method-level tags too). To run the assertion gate use the four-flag
 * override per project_surefire_quirks.md:
 * {@code ./mvnw -pl retrieval-graph-snapshot test -DexcludedGroups= -Dgroups=stress
 *   -Dtest=GraphSnapshotInterfaceMemoryTest#assertNoRegression
 *   -Dsurefire.failIfNoSpecifiedTests=false}
 */
class GraphSnapshotInterfaceMemoryTest {

    private static final int ARTIFACT_COUNT = 30_000;
    private static final int LINK_COUNT = 60_000;
    private static final long SAMPLER_INTERVAL_MS = 50;

    // Post-054 baselines from T001 (m0-results-055.md, 2026-05-27).
    private static final long T001_PEAK_HEAP_DELTA_MB = 216;
    private static final long T001_LOAD_PLUS_TRAVERSAL_MS = 993; // 908 + 85

    // Tolerance thresholds.
    private static final long PEAK_HEAP_CEILING_MB = (long) (T001_PEAK_HEAP_DELTA_MB * 1.10); // 238 MB
    private static final long WALL_CLOCK_CEILING_MS = (long) (T001_LOAD_PLUS_TRAVERSAL_MS * 1.50); // 1490 ms

    @TempDir
    Path tempDir;

    // ===== (a) measureBaseline — @Disabled one-shot measurement =====

    /**
     * One-shot measurement: loads the M-0 fixture, samples peak heap via
     * {@link MemoryMXBean} at 50 ms cadence on a side thread, and prints
     * results. Disabled by default; re-enable temporarily to re-capture if
     * the JVM, Jackson version, or fixture shape changes.
     *
     * <p>Run via:
     * {@code ./mvnw -pl retrieval-graph-snapshot test
     *   -Dtest=GraphSnapshotInterfaceMemoryTest#measureBaseline}
     */
    @Disabled("One-shot measurement — see T028 notes. Baselines captured 2026-05-27 (216 MB peak, 908 ms load). Re-enable to re-measure.")
    @Test
    void measureBaseline() throws Exception {
        Path fixture = tempDir.resolve("t028-measurement.json");
        writeRealisticSnapshot(fixture, ARTIFACT_COUNT, LINK_COUNT);

        long fixtureBytes = java.nio.file.Files.size(fixture);

        System.gc();
        sleep(200);
        System.gc();
        sleep(100);
        long preGcHeap = usedHeap();

        AtomicLong peakDuringLoad = new AtomicLong(preGcHeap);
        AtomicBoolean stopSampler = new AtomicBoolean(false);
        Thread sampler = startMemorySampler(peakDuringLoad, stopSampler);

        long loadStart = System.nanoTime();
        GraphSnapshot snapshot = new GraphSnapshotStore().load(fixture);
        long loadEnd = System.nanoTime();

        stopSampler.set(true);
        sampler.join();
        long loadWallClockMs = (loadEnd - loadStart) / 1_000_000;

        System.gc();
        sleep(200);
        System.gc();
        sleep(100);
        long postLoadSteadyState = usedHeap();

        // Traversal proxy (same as T001 pattern).
        GraphTraversalService traversal = new GraphTraversalService();
        String startId = "java.class:Artifact0";
        String pathTarget = "java.class:Artifact" + (ARTIFACT_COUNT / 2);
        String impactOrigin = "java.class:Artifact" + (ARTIFACT_COUNT - 1);

        long traversalStart = System.nanoTime();
        Optional<GraphPath> path = traversal.findPath(snapshot, startId, pathTarget, 5);
        ImpactTraversalResult impact = traversal.findImpacted(snapshot, impactOrigin, 5);
        long traversalEnd = System.nanoTime();
        long traversalWallClockMs = (traversalEnd - traversalStart) / 1_000_000;

        // Print results (written to stdout so they appear in Maven Surefire output).
        System.out.printf("## InMemoryGraphSnapshot (Feature 055) baselines%n");
        System.out.printf("Fixture: %d MB (%d artifacts, %d links)%n",
                fixtureBytes / 1024 / 1024, ARTIFACT_COUNT, LINK_COUNT);
        System.out.printf("Peak heap delta during load: %d MB%n",
                (peakDuringLoad.get() - preGcHeap) / 1024 / 1024);
        System.out.printf("Post-load steady-state delta: %d MB%n",
                (postLoadSteadyState - preGcHeap) / 1024 / 1024);
        System.out.printf("Load wall-clock: %d ms%n", loadWallClockMs);
        System.out.printf("Traversal wall-clock: %d ms%n", traversalWallClockMs);
        System.out.printf("findPath present: %b, findImpacted hops: %d%n",
                path.isPresent(), impact.hops().size());

        // No assertions — this is a measurement-only method.
        assertThat(snapshot.artifactCount()).isEqualTo(ARTIFACT_COUNT);
    }

    // ===== (b) assertNoRegression — @Tag("stress") assertion gate =====

    /**
     * Assertion gate: verifies that the current {@link InMemoryGraphSnapshot}
     * does not regress on peak heap or wall-clock relative to the post-054
     * baselines captured by T001.
     *
     * <p>Excluded from default {@code ./mvnw verify} by
     * {@code <excludedGroups>stress</excludedGroups>} in
     * {@code retrieval-graph-snapshot/pom.xml}. Run explicitly:
     * {@code ./mvnw verify -Dgroups=stress -pl retrieval-graph-snapshot}.
     *
     * <p>Assertions:
     * <ul>
     *   <li>Peak heap delta ≤ {@value T001_PEAK_HEAP_DELTA_MB} MB × 1.10 = {@value PEAK_HEAP_CEILING_MB} MB</li>
     *   <li>Load + traversal wall-clock ≤ {@value T001_LOAD_PLUS_TRAVERSAL_MS} ms × 1.50 = {@value WALL_CLOCK_CEILING_MS} ms</li>
     * </ul>
     *
     * <p>If this assertion fails, it is a real signal that 055 regressed
     * memory or wall-clock vs post-054. Report it; do not paper over it.
     */
    @Tag("stress")
    @Test
    void assertNoRegression() throws Exception {
        Path fixture = tempDir.resolve("t028-regression.json");
        writeRealisticSnapshot(fixture, ARTIFACT_COUNT, LINK_COUNT);

        System.gc();
        sleep(200);
        System.gc();
        sleep(100);
        long preGcHeap = usedHeap();

        AtomicLong peakDuringLoad = new AtomicLong(preGcHeap);
        AtomicBoolean stopSampler = new AtomicBoolean(false);
        Thread sampler = startMemorySampler(peakDuringLoad, stopSampler);

        long loadStart = System.nanoTime();
        GraphSnapshot snapshot = new GraphSnapshotStore().load(fixture);
        long loadEnd = System.nanoTime();

        stopSampler.set(true);
        sampler.join();
        long loadWallClockMs = (loadEnd - loadStart) / 1_000_000;

        long peakDeltaMb = (peakDuringLoad.get() - preGcHeap) / 1024 / 1024;

        // Traversal proxy.
        GraphTraversalService traversal = new GraphTraversalService();
        String startId = "java.class:Artifact0";
        String pathTarget = "java.class:Artifact" + (ARTIFACT_COUNT / 2);
        String impactOrigin = "java.class:Artifact" + (ARTIFACT_COUNT - 1);

        long traversalStart = System.nanoTime();
        traversal.findPath(snapshot, startId, pathTarget, 5);
        traversal.findImpacted(snapshot, impactOrigin, 5);
        long traversalEnd = System.nanoTime();
        long traversalWallClockMs = (traversalEnd - traversalStart) / 1_000_000;
        long totalWallClockMs = loadWallClockMs + traversalWallClockMs;

        System.out.printf("[T028 assertNoRegression] peak heap delta = %d MB (ceiling %d MB)%n",
                peakDeltaMb, PEAK_HEAP_CEILING_MB);
        System.out.printf("[T028 assertNoRegression] load + traversal wall-clock = %d ms (ceiling %d ms)%n",
                totalWallClockMs, WALL_CLOCK_CEILING_MS);

        assertThat(peakDeltaMb)
                .as("Peak heap delta during load (%d MB) must not exceed T001 baseline %d MB + 10%% = %d MB",
                        peakDeltaMb, T001_PEAK_HEAP_DELTA_MB, PEAK_HEAP_CEILING_MB)
                .isLessThanOrEqualTo(PEAK_HEAP_CEILING_MB);

        assertThat(totalWallClockMs)
                .as("Load + traversal wall-clock (%d ms) must not exceed T001 baseline %d ms × 1.50 = %d ms",
                        totalWallClockMs, T001_LOAD_PLUS_TRAVERSAL_MS, WALL_CLOCK_CEILING_MS)
                .isLessThanOrEqualTo(WALL_CLOCK_CEILING_MS);

        assertThat(snapshot.artifactCount()).isEqualTo(ARTIFACT_COUNT);
    }

    // ===== Fixture generation (mirrors M0Post054BaselineMeasurementTest) =====

    private void writeRealisticSnapshot(Path file, int artifactCount, int linkCount)
            throws java.io.IOException {
        Random random = new Random(54);
        List<Artifact> artifacts = new ArrayList<>(artifactCount);
        for (int i = 0; i < artifactCount; i++) {
            artifacts.add(synthesizeArtifact(i, random));
        }
        List<Link> links = new ArrayList<>(linkCount);
        for (int i = 0; i < linkCount; i++) {
            int source = random.nextInt(artifactCount);
            int target = (source + 1 + random.nextInt(Math.max(1, artifactCount - source - 1))) % artifactCount;
            links.add(synthesizeLink("java.class:Artifact" + source, "java.class:Artifact" + target, i));
        }
        GraphSnapshot snapshot = new GraphSnapshotStore().build("m0-generation", "m0-generation", artifacts, links);
        new GraphSnapshotStore().save(file, snapshot);
    }

    private Artifact synthesizeArtifact(int index, Random random) {
        StringBuilder st = new StringBuilder(1024);
        for (int i = 0; i < 50; i++) {
            st.append("methodName").append(random.nextInt(1000)).append(' ');
            st.append("fieldRef").append(random.nextInt(1000)).append(' ');
        }
        return new Artifact(
                "java.class:Artifact" + index,
                "java.class",
                "module-" + (index % 20),
                "Artifact" + index,
                "com.example.module" + (index % 20) + ".Artifact" + index,
                "Synthetic artifact " + index + " for T028 memory test.",
                st.toString(),
                "src/main/java/com/example/module" + (index % 20) + "/Artifact" + index + ".java",
                Map.of("line", index),
                "t028-fixture-builder",
                "m0-generation",
                List.of(new Evidence("t028-fixture-builder",
                        "src/main/java/com/example/module" + (index % 20) + "/Artifact" + index + ".java",
                        1, 100, "class Artifact" + index, "synthetic", Confidence.EXACT)));
    }

    private Link synthesizeLink(String sourceId, String targetId, int index) {
        return new Link("link-" + index, sourceId, targetId, "calls",
                Confidence.EXACT, "synthetic", Map.of("kind", "method-call"),
                "t028-fixture-builder", "m0-generation",
                List.of(new Evidence("t028-fixture-builder", "src/Link.java", 1, 1,
                        sourceId + " -> " + targetId, "synthetic", Confidence.EXACT)));
    }

    // ===== Memory sampling helpers =====

    private long usedHeap() {
        MemoryMXBean mx = ManagementFactory.getMemoryMXBean();
        return mx.getHeapMemoryUsage().getUsed();
    }

    private Thread startMemorySampler(AtomicLong peak, AtomicBoolean stop) {
        Thread t = new Thread(() -> {
            while (!stop.get()) {
                long used = usedHeap();
                peak.updateAndGet(prev -> Math.max(prev, used));
                try {
                    Thread.sleep(SAMPLER_INTERVAL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "t028-memory-sampler");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
