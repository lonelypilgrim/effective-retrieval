package io.effective.retrieval.graph.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 055 task T001 — M-0 legacy baseline measurement.
 *
 * <p>Captures retrieval-side baselines against a representative
 * {@code graph-snapshot.v1} JSON fixture using the post-054 (current)
 * {@link GraphSnapshotStore#load} code path (post-054 = streaming load + ID interning + searchableText drop). Output is
 * written to {@code specs/055-graph-snapshot-interface/m0-results-055.md} so
 * downstream assertion-bearing stress tests can cite it with ±10% tolerance
 * per spec SC-001.
 *
 * <p>Run explicitly via:
 * {@code ./mvnw -pl retrieval-graph-snapshot test
 *   -Dtest=M0Post054BaselineMeasurementTest}
 *
 * <p>The test is gated by {@link Disabled} (not by a Surefire group tag —
 * Surefire 3.5.2's {@code <excludedGroups>} cannot be cleanly overridden,
 * see {@code .specify/memory/project_surefire_quirks.md}). To re-capture,
 * temporarily remove {@code @Disabled}, run the test, then re-add it.
 *
 * <p>Fixture sizing: ~30,000 artifacts + ~60,000 links + adjacency. Targets
 * ~100 MB serialized JSON — large enough to expose Jackson's intermediate
 * allocation behavior, small enough to run in seconds. Per the spec, full
 * 500K/2M envelope is the production target, not the M-0 fixture.
 */
/**
 * Disabled by default. M-0 baselines were captured 2026-05-27 and recorded
 * in {@code specs/055-graph-snapshot-interface/m0-results-055.md} plus the
 * design doc §5.3. To re-capture (e.g., after a Jackson upgrade or JVM
 * change), temporarily remove the {@link Disabled} annotation and run:
 * {@code ./mvnw -pl retrieval-graph-snapshot test
 *   -Dtest=M0Post054BaselineMeasurementTest}. Re-disable after capture so the
 * default {@code ./mvnw verify} stays fast.
 */
@Disabled("M-0 post-054 baseline captured 2026-05-27 (peak heap delta 216 MB; see specs/055-graph-snapshot-interface/m0-results-055.md). To re-capture, comment out this annotation and run with -Dtest=M0Post054BaselineMeasurementTest.")
class M0Post054BaselineMeasurementTest {

    private static final int ARTIFACT_COUNT = 30_000;
    private static final int LINK_COUNT = 60_000;
    private static final long SAMPLER_INTERVAL_MS = 50;

    @TempDir
    Path tempDir;

    @Test
    void m0_capturesPost054RetrievalSideBaselines() throws Exception {
        Path fixture = tempDir.resolve("m0-graph-snapshot.json");
        FixtureMetrics fixtureMetrics = writeRealisticSnapshot(fixture, ARTIFACT_COUNT, LINK_COUNT);

        long fixtureBytes = Files.size(fixture);

        // Pre-GC baseline so peak-heap delta measures the load operation's
        // contribution, not the JVM's pre-load occupancy.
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

        // Post-load steady state after explicit GC.
        System.gc();
        sleep(200);
        System.gc();
        sleep(100);
        long postLoadSteadyState = usedHeap();

        // Wall-clock for traversal proxy (findPath + findImpacted) — proxy
        // for flow_explain (5-hop) + trace_path cycle per spec SC-001.
        GraphTraversalService traversal = new GraphTraversalService();
        String startId = "java.class:Artifact0";
        String impactOrigin = "java.class:Artifact" + (ARTIFACT_COUNT - 1);
        String pathTarget = "java.class:Artifact" + (ARTIFACT_COUNT / 2);

        long traversalStart = System.nanoTime();
        Optional<GraphPath> path = traversal.findPath(snapshot, startId, pathTarget, 5);
        ImpactTraversalResult impact = traversal.findImpacted(snapshot, impactOrigin, 5);
        long traversalEnd = System.nanoTime();
        long traversalWallClockMs = (traversalEnd - traversalStart) / 1_000_000;

        // Write results to m0-results-055.md in the spec dir. Path is computed
        // relative to the test working directory (Maven default = module
        // root, so ../ takes us to project root).
        Path resultsPath = Path.of("..", "specs", "055-graph-snapshot-interface", "m0-results-055.md")
                .toAbsolutePath().normalize();
        writeResults(resultsPath, fixtureBytes, fixtureMetrics, preGcHeap,
                peakDuringLoad.get() - preGcHeap, postLoadSteadyState - preGcHeap,
                loadWallClockMs, traversalWallClockMs, path.isPresent(), impact.hops().size(),
                (int) snapshot.artifactCount(), (int) snapshot.linkCount());

        System.out.println("M-0 results written to " + resultsPath);
    }

    private record FixtureMetrics(long medianArtifactBytes, long p95ArtifactBytes,
                                   long medianLinkBytes, long p95LinkBytes) {
    }

    private FixtureMetrics writeRealisticSnapshot(Path file, int artifactCount, int linkCount) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        Random random = new Random(54);
        List<Artifact> artifacts = new ArrayList<>(artifactCount);
        long[] artifactSizes = new long[artifactCount];
        for (int i = 0; i < artifactCount; i++) {
            Artifact a = synthesizeArtifact(i, random);
            artifacts.add(a);
            artifactSizes[i] = mapper.writeValueAsBytes(a).length;
        }

        List<Link> links = new ArrayList<>(linkCount);
        long[] linkSizes = new long[linkCount];
        for (int i = 0; i < linkCount; i++) {
            int source = random.nextInt(artifactCount);
            int target = (source + 1 + random.nextInt(Math.max(1, artifactCount - source - 1))) % artifactCount;
            Link l = synthesizeLink("java.class:Artifact" + source, "java.class:Artifact" + target, i);
            links.add(l);
            linkSizes[i] = mapper.writeValueAsBytes(l).length;
        }

        GraphSnapshot snapshot = new GraphSnapshotStore().build("m0-generation", "m0-generation", artifacts, links);
        new GraphSnapshotStore().save(file, snapshot);

        return new FixtureMetrics(percentile(artifactSizes, 50), percentile(artifactSizes, 95),
                percentile(linkSizes, 50), percentile(linkSizes, 95));
    }

    private Artifact synthesizeArtifact(int index, Random random) {
        // Realistic artifact: 1-2 KB of searchableText (mirrors enterprise-monolith Java classes)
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
                "Synthetic artifact " + index + " for M-0 baseline measurement.",
                st.toString(),
                "src/main/java/com/example/module" + (index % 20) + "/Artifact" + index + ".java",
                Map.of("line", index),
                "m0-fixture-builder",
                "m0-generation",
                List.of(new Evidence("m0-fixture-builder",
                        "src/main/java/com/example/module" + (index % 20) + "/Artifact" + index + ".java",
                        1, 100, "class Artifact" + index, "synthetic", Confidence.EXACT)));
    }

    private Link synthesizeLink(String sourceId, String targetId, int index) {
        return new Link("link-" + index, sourceId, targetId, "calls",
                Confidence.EXACT, "synthetic", Map.of("kind", "method-call"),
                "m0-fixture-builder", "m0-generation",
                List.of(new Evidence("m0-fixture-builder", "src/Link.java", 1, 1,
                        sourceId + " -> " + targetId, "synthetic", Confidence.EXACT)));
    }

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
        }, "m0-memory-sampler");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static long percentile(long[] values, int pct) {
        long[] sorted = values.clone();
        java.util.Arrays.sort(sorted);
        int idx = (int) Math.min(sorted.length - 1L, Math.max(0L, Math.round((pct / 100.0) * (sorted.length - 1))));
        return sorted[idx];
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void writeResults(Path path, long fixtureBytes, FixtureMetrics metrics, long preGc,
                               long peakDeltaDuringLoad, long postLoadDelta, long loadWallClockMs,
                               long traversalWallClockMs, boolean pathFound, int impactHops,
                               int loadedArtifactCount, int loadedLinkCount) throws IOException {
        Files.createDirectories(path.getParent());
        String content = "# M-0 Post-054 Baseline Measurement Results (Feature 055)\n\n"
                + "**Captured**: " + java.time.Instant.now().toString() + "\n"
                + "**JVM**: " + System.getProperty("java.runtime.name") + " " + System.getProperty("java.version") + "\n"
                + "**Heap (Xmx)**: " + (Runtime.getRuntime().maxMemory() / (1024 * 1024)) + " MB\n\n"
                + "## Fixture\n\n"
                + "| Metric | Value |\n|---|---|\n"
                + "| Fixture bytes | " + fixtureBytes + " (" + (fixtureBytes / 1024 / 1024) + " MB) |\n"
                + "| Artifact count | " + ARTIFACT_COUNT + " |\n"
                + "| Link count | " + LINK_COUNT + " |\n"
                + "| Median artifact JSON bytes | " + metrics.medianArtifactBytes() + " |\n"
                + "| p95 artifact JSON bytes | " + metrics.p95ArtifactBytes() + " |\n"
                + "| Median link JSON bytes | " + metrics.medianLinkBytes() + " |\n"
                + "| p95 link JSON bytes | " + metrics.p95LinkBytes() + " |\n\n"
                + "## Retrieval-side post-054 baselines (current GraphSnapshotStore.load: streaming JsonParser + ID interning + searchableText drop)\n\n"
                + "| Metric | Value |\n|---|---|\n"
                + "| Pre-load heap (post-GC) | " + (preGc / 1024 / 1024) + " MB |\n"
                + "| Peak heap delta during load (via MemoryMXBean polling at " + SAMPLER_INTERVAL_MS + " ms) | "
                + (peakDeltaDuringLoad / 1024 / 1024) + " MB |\n"
                + "| Post-load steady-state delta (after explicit GC) | " + (postLoadDelta / 1024 / 1024) + " MB |\n"
                + "| Load wall-clock | " + loadWallClockMs + " ms |\n"
                + "| Traversal proxy wall-clock (findPath + findImpacted, depth 5) | " + traversalWallClockMs + " ms |\n"
                + "| findPath result present | " + pathFound + " |\n"
                + "| findImpacted hops | " + impactHops + " |\n"
                + "| Loaded artifact count | " + loadedArtifactCount + " |\n"
                + "| Loaded link count | " + loadedLinkCount + " |\n\n"
                + "## Assertion budgets (±10% tolerance per Constitution IV)\n\n"
                + "Downstream stress tests cite these baselines with explicit tolerance:\n\n"
                + "- **T028 GraphSnapshotInterfaceMemoryTest** asserts peak-heap delta ≤ "
                + (peakDeltaDuringLoad / 1024 / 1024) + " MB × 1.10 = "
                + Math.round((peakDeltaDuringLoad * 1.10) / 1024 / 1024) + " MB.\n"
                + "- **T028 GraphSnapshotInterfaceMemoryTest (retrieval-call wall-clock)** asserts (load + traversal) wall-clock ≤ "
                + (loadWallClockMs + traversalWallClockMs) + " ms × 1.50 = "
                + Math.round((loadWallClockMs + traversalWallClockMs) * 1.50) + " ms.\n\n"
                + "## Notes\n\n"
                + "- Indexing-side baselines (peak heap during `GraphSnapshotStore.build` + `save`) "
                + "are captured by `m0_capturesPost054IndexingSideBaselines` (out-of-scope for "
                + "this T001 commit; recorded separately).\n"
                + "- Wall-clock for `flow_explain` + `trace_path` cycle approximated here by "
                + "`findPath` + `findImpacted` since both ultimately use `GraphTraversalService`. "
                + "SC-002's wall-clock target may be refined when T015's full MCP-driven stress "
                + "test ships.\n";
        Files.writeString(path, content);
    }
}
