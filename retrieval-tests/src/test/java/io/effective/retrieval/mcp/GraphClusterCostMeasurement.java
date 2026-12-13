package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.MethodTrace;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 455 (FR-001 step 1, plan D2), opt-in with {@code -Der.measure.graph=true}. With the shipped plugin set
 * and clustering enabled, on synthetic-2000 and repo-6, it measures:
 * <ul>
 *   <li>a forced full index: wall, exact calling-thread bytes, and the traced time of the cluster step and of
 *       {@code LeidenClusterAlgorithm.run} (NEW-07, R1b);</li>
 *   <li>bytes and ns per materialized {@code Link}, against ID-only iteration, and each served operation's
 *       {@code materializeLink} count, wall and exact bytes (GPH-11, R2 and R2t);</li>
 *   <li>the indexing after-GC live peak (NEW-09, R3b).</li>
 * </ul>
 * Output, in {@code -Der.measure.graph.out}: {@code step1.json} plus each corpus's {@code graph-snapshot.json},
 * which step 2 reads.
 */
@Isolated
@EnabledIfSystemProperty(named = "er.measure.graph", matches = "true")
class GraphClusterCostMeasurement {

    static final String PROFILE = "pluginSettings:\n  clustering:\n    enabled: true\n";
    private static final String INDEX = "io.effective.retrieval.core.runtime.index.IndexingCoordinator::index";
    private static final String STEP = "io.effective.retrieval.cluster.core.DefaultClusterIndexingStep::buildAndPersist";
    private static final String RUN = "io.effective.retrieval.cluster.core.LeidenClusterAlgorithm::run";
    private static final String MATERIALIZE =
            "io.effective.retrieval.graph.snapshot.InMemoryGraphSnapshot::materializeLink";
    private static final int WARMUP = 2;
    private static final int SAMPLES = 5;
    private static final int LINK_WARMUP = 3;
    private static final int LINK_ROUNDS = 5;
    private static final int TOP = 50;
    private static final long GC_PERIOD_MS = 250;

    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    @TempDir
    Path dir;

    @Test
    void measure() throws Exception {
        THREADS.setThreadAllocatedMemoryEnabled(true);
        Path out = Path.of(System.getProperty("er.measure.graph.out", "target/graph-cluster-cost"));
        Files.createDirectories(out);
        Path reactor = IndexingPassHarness.reactorRoot();
        assertThat(IndexingPassHarness.pluginIds())
                .hasSize(IndexingPassHarness.distributionPluginModules(reactor).size());
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("feature", "455-graph-cluster-allocation");
        report.put("step", 1);
        report.put("head", System.getProperty("er.measure.head", "unknown"));
        report.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        report.put("maxHeapBytes", Runtime.getRuntime().maxMemory());
        List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
        report.put("jacocoAgent", args.stream().anyMatch(a -> a.contains("jacoco")));
        report.put("plugins", IndexingPassHarness.pluginIds().size());

        Map<String, Object> corpora = new LinkedHashMap<>();
        Path synthetic = dir.resolve("synthetic-2000");
        ServingVerificationHarness.corpus(synthetic, 2000);
        corpora.put("synthetic-2000", corpus("synthetic-2000", synthetic, out));
        Path repo = dir.resolve("repo-6");
        Files.createDirectories(repo);
        report.put("repo6Skipped", SearchStoredFieldCostMeasurement.copyModules(reactor, repo,
                SearchStoredFieldCostMeasurement.REPO_6));
        corpora.put("repo-6", corpus("repo-6", repo, out));
        report.put("corpora", corpora);

        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(out.resolve("step1.json").toFile(),
                report);
        System.out.println("GRAPH455-MEASURE wrote " + out.toAbsolutePath());
    }

    private Map<String, Object> corpus(String name, Path root, Path out) throws Exception {
        Files.writeString(root.resolve("retrieval-profile.yml"), PROFILE);
        RetrievalService service = IndexingPassHarness.service(root);
        service.indexProjectForced(root);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("index", index(service, root));

        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        GraphSnapshot snapshot = new GraphSnapshotStore().load(snapshotPath);
        row.put("artifacts", snapshot.artifactCount());
        row.put("links", snapshot.linkCount());
        List<String> ids = new ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            ids.add(artifact.id());
        }
        ids.sort(Comparator.naturalOrder());
        row.put("perLink", perLink(snapshot, ids));
        List<String> top = topByDegree(snapshot, ids);
        row.put("topDegree", List.of(degree(snapshot, top.getFirst()), degree(snapshot, top.getLast())));
        Map<String, Object> serve = new LinkedHashMap<>();
        serve.put("impact", operation(() -> top.forEach(id -> service.impact(new ImpactQuery(id, null, null)))));
        serve.put("queryGraph", operation(() -> top.forEach(id -> service.queryGraph(
                new RetrievalService.GraphQueryRequest(id, Set.of(), RetrievalService.Direction.BOTH, 2, Map.of(),
                        null, 100, 5000)))));
        serve.put("traverse", operation(() -> top.forEach(id -> service.traverse(new RetrievalService.TraverseQuery(
                id, null, 3, 25, Set.of(), RetrievalService.TraverseDirection.FORWARD)))));
        row.put("serve", serve);
        row.put("indexingHeap", indexingHeap(service, root));
        Files.copy(snapshotPath, out.resolve(name + ".json"), StandardCopyOption.REPLACE_EXISTING);
        System.out.println("GRAPH455-MEASURE " + name + " " + row);
        return row;
    }

    private Map<String, Object> index(RetrievalService service, Path root) throws Exception {
        for (int i = 0; i < WARMUP; i++) {
            service.indexProjectForced(root);
        }
        List<Long> wall = new ArrayList<>();
        List<Long> bytes = new ArrayList<>();
        for (int i = 0; i < SAMPLES; i++) {
            long b0 = THREADS.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            service.indexProjectForced(root);
            wall.add(System.nanoTime() - t0);
            bytes.add(THREADS.getCurrentThreadAllocatedBytes() - b0);
        }
        MethodTrace.Result trace = MethodTrace.trace(dir, List.of(INDEX, STEP, RUN), 1,
                () -> service.indexProjectForced(root));
        assertThat(trace.outermost("LeidenClusterAlgorithm::run"))
                .as("clustering must run exactly once per forced pass (clustering enabled in the profile)")
                .hasSize(1);
        Map<String, Object> index = new LinkedHashMap<>();
        index.put("wallNanos", wall);
        index.put("bytes", bytes);
        index.put("tracedIndexNanos", trace.nanos("IndexingCoordinator::index"));
        index.put("clusterStepNanos", trace.nanos("DefaultClusterIndexingStep::buildAndPersist"));
        index.put("leidenRunNanos", trace.nanos("LeidenClusterAlgorithm::run"));
        index.put("leidenRunCount", trace.outermost("LeidenClusterAlgorithm::run").size());
        return index;
    }

    /** Bytes and ns per materialized {@code Link} from {@code linksFrom}, and per edge from {@code neighborsOut}. */
    static Map<String, Object> perLink(GraphSnapshot snapshot, List<String> ids) {
        long links = 0;
        long linkBytes = 0;
        long linkNanos = 0;
        long edges = 0;
        long edgeBytes = 0;
        long edgeNanos = 0;
        long sink = 0;
        for (int round = 0; round < LINK_WARMUP + LINK_ROUNDS; round++) {
            long l = 0;
            long b0 = THREADS.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            for (String id : ids) {
                for (Link link : snapshot.linksFrom(id)) {
                    sink += link.type().length();
                    l++;
                }
            }
            long t1 = System.nanoTime();
            long b1 = THREADS.getCurrentThreadAllocatedBytes();
            long e = 0;
            for (String id : ids) {
                for (String neighbor : snapshot.neighborsOut(id)) {
                    sink += neighbor.length();
                    e++;
                }
            }
            long t2 = System.nanoTime();
            long b2 = THREADS.getCurrentThreadAllocatedBytes();
            if (round >= LINK_WARMUP) {
                links += l;
                linkBytes += b1 - b0;
                linkNanos += t1 - t0;
                edges += e;
                edgeBytes += b2 - b1;
                edgeNanos += t2 - t1;
            }
        }
        assertThat(links).as("the snapshot materializes links").isPositive();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("rounds", LINK_ROUNDS);
        row.put("linksPerRound", links / LINK_ROUNDS);
        row.put("bytesPerLink", (double) linkBytes / links);
        row.put("nanosPerLink", (double) linkNanos / links);
        row.put("edgesPerRound", edges / LINK_ROUNDS);
        row.put("bytesPerEdge", edges == 0 ? 0 : (double) edgeBytes / edges);
        row.put("nanosPerEdge", edges == 0 ? 0 : (double) edgeNanos / edges);
        row.put("sink", sink % 7);
        return row;
    }

    private static List<String> topByDegree(GraphSnapshot snapshot, List<String> ids) {
        Map<String, Integer> degrees = new LinkedHashMap<>();
        ids.forEach(id -> degrees.put(id, degree(snapshot, id)));
        return ids.stream()
                .sorted(Comparator.comparingInt((String id) -> -degrees.get(id)).thenComparing(Comparator.naturalOrder()))
                .limit(TOP).toList();
    }

    private static int degree(GraphSnapshot snapshot, String id) {
        int n = 0;
        for (String ignored : snapshot.neighborsOut(id)) {
            n++;
        }
        for (String ignored : snapshot.neighborsIn(id)) {
            n++;
        }
        return n;
    }

    private Map<String, Object> operation(MethodTrace.Action round) throws Exception {
        for (int i = 0; i < WARMUP; i++) {
            round.run();
        }
        long b0 = THREADS.getCurrentThreadAllocatedBytes();
        long t0 = System.nanoTime();
        round.run();
        long wall = System.nanoTime() - t0;
        long bytes = THREADS.getCurrentThreadAllocatedBytes() - b0;
        MethodTrace.Result trace = MethodTrace.trace(dir, List.of(MATERIALIZE), 1, round);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("calls", TOP);
        row.put("wallNanos", wall);
        row.put("bytes", bytes);
        row.put("materializeLinkCount", trace.count("InMemoryGraphSnapshot::materializeLink"));
        return row;
    }

    /** After-GC live heap during one forced pass, sampled by a 250 ms {@code System.gc()} thread (a lower bound). */
    private Map<String, Object> indexingHeap(RetrievalService service, Path root) throws Exception {
        var memory = ManagementFactory.getMemoryMXBean();
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(100);
        }
        long baseline = memory.getHeapMemoryUsage().getUsed();
        Path dump = Files.createTempFile(dir, "heap", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable("jdk.GCHeapSummary");
            recording.start();
            Thread sampler = Thread.ofPlatform().daemon().start(() -> {
                try {
                    while (!Thread.currentThread().isInterrupted()) {
                        Thread.sleep(GC_PERIOD_MS);
                        System.gc();
                    }
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                service.indexProjectForced(root);
            } finally {
                sampler.interrupt();
                sampler.join();
            }
            recording.stop();
            recording.dump(dump);
        }
        long peak = 0;
        int samples = 0;
        for (RecordedEvent event : RecordingFile.readAllEvents(dump)) {
            if (event.getEventType().getName().equals("jdk.GCHeapSummary") && "After GC".equals(event.getString("when"))) {
                peak = Math.max(peak, event.getLong("heapUsed"));
                samples++;
            }
        }
        Files.deleteIfExists(dump);
        assertThat(samples).as("after-GC heap samples during the pass").isPositive();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("baselineBytes", baseline);
        row.put("afterGcPeakBytes", peak);
        row.put("afterGcSamples", samples);
        row.put("gcPeriodMs", GC_PERIOD_MS);
        return row;
    }
}
