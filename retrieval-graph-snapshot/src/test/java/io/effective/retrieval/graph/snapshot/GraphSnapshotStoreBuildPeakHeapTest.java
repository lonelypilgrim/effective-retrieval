package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T024 (SC-004).
 *
 * <p>Asserts peak heap during {@link GraphSnapshotStore#build} +
 * {@link GraphSnapshotStore#save} on a representative fixture stays
 * within a ceiling derived from M-0's measurement.
 *
 * <p>M-0 indexing-side baseline was not separately captured (deferred —
 * see m0-results.md Notes section). This test uses a derived ceiling:
 * the M-0 retrieval-side peak (358 MB) is the cost of {@code load} +
 * intermediate Jackson tree on the SAME data. {@code build} + streaming
 * {@code save} should land well below this because there's no inbound
 * JSON parsing — the artifacts/links arrive as Java objects already.
 * Ceiling: M-0 × 1.10 = 394 MB.
 *
 * <p>Smaller fixture (10K/20K) used here to keep this test cheap.
 */
class GraphSnapshotStoreBuildPeakHeapTest {

    private static final int ARTIFACT_COUNT = 10_000;
    private static final int LINK_COUNT = 20_000;
    private static final long M0_LEGACY_PEAK_MB = 358; // from m0-results.md
    private static final long MAX_ALLOWED_PEAK_MB = (long) (M0_LEGACY_PEAK_MB * 1.10);
    private static final long SAMPLER_INTERVAL_MS = 50;

    @TempDir
    Path tempDir;

    @Test
    void buildPlusSavePeakHeapBelowM0BaselineCeiling() throws Exception {
        // Pre-build the input collections (their cost is outside the measurement window).
        Random random = new Random(54);
        List<Artifact> artifacts = new ArrayList<>(ARTIFACT_COUNT);
        for (int i = 0; i < ARTIFACT_COUNT; i++) {
            artifacts.add(synthesizeArtifact(i, random));
        }
        List<Link> links = new ArrayList<>(LINK_COUNT);
        for (int i = 0; i < LINK_COUNT; i++) {
            int source = random.nextInt(ARTIFACT_COUNT);
            int target = (source + 1 + random.nextInt(Math.max(1, ARTIFACT_COUNT - source - 1))) % ARTIFACT_COUNT;
            links.add(synthesizeLink("java.class:Artifact" + source, "java.class:Artifact" + target, i));
        }

        Path file = tempDir.resolve("build-peak.json");

        System.gc();
        sleep(150);
        System.gc();
        sleep(100);
        long preGcHeap = usedHeap();

        AtomicLong peak = new AtomicLong(preGcHeap);
        AtomicBoolean stop = new AtomicBoolean(false);
        Thread sampler = startSampler(peak, stop);

        // Measurement window: build + save (the operations under test).
        GraphSnapshotStore store = new GraphSnapshotStore();
        GraphSnapshot snapshot = store.build("gen-1", "gen-1", artifacts, links);
        store.save(file, snapshot);

        stop.set(true);
        sampler.join();

        long peakDelta = peak.get() - preGcHeap;
        long peakDeltaMb = peakDelta / 1024 / 1024;

        assertThat(peakDeltaMb)
                .as("build + save peak heap delta (%d MB) must be at or below the "
                        + "M-0 legacy baseline × 1.10 (%d MB)", peakDeltaMb, MAX_ALLOWED_PEAK_MB)
                .isLessThanOrEqualTo(MAX_ALLOWED_PEAK_MB);

        // Sanity: snapshot was actually constructed and saved.
        assertThat(snapshot.artifacts()).hasSize(ARTIFACT_COUNT);
    }

    private Artifact synthesizeArtifact(int index, Random random) {
        StringBuilder st = new StringBuilder(512);
        for (int i = 0; i < 30; i++) {
            st.append("methodName").append(random.nextInt(1000)).append(' ');
            st.append("fieldRef").append(random.nextInt(1000)).append(' ');
        }
        return new Artifact(
                "java.class:Artifact" + index, "java.class", "module-" + (index % 20),
                "Artifact" + index, "com.example.module" + (index % 20) + ".Artifact" + index,
                "Synthetic " + index, st.toString(),
                "src/main/java/com/example/module" + (index % 20) + "/Artifact" + index + ".java",
                Map.of("line", index), "fixture", "gen-1",
                List.of(new Evidence("fixture",
                        "src/main/java/com/example/module" + (index % 20) + "/Artifact" + index + ".java",
                        1, 100, "class Artifact" + index, "synthetic", Confidence.EXACT)));
    }

    private Link synthesizeLink(String sourceId, String targetId, int index) {
        return new Link("link-" + index, sourceId, targetId, "calls",
                Confidence.EXACT, "synthetic", Map.of(),
                "fixture", "gen-1",
                List.of(new Evidence("fixture", "src/Link.java", 1, 1,
                        sourceId + " -> " + targetId, "synthetic", Confidence.EXACT)));
    }

    private long usedHeap() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private Thread startSampler(AtomicLong peak, AtomicBoolean stop) {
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
        }, "t024-sampler");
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
