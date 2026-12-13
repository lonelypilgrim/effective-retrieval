package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.runtime.output.MethodTrace;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 453 (SVC-03, FR-001, US1/US3): what {@code RelatedContextPacker.pack} costs a warm served assemble
 * across a {@code maxResponseSize} sweep, and where a served search's and assemble's sampled allocation goes,
 * on the synthetic 2,000-class corpus and on {@code repo-6} (452's six-module copy of this repository).
 * Opt-in; writes the JSON {@code specs/453-packing-allocation/evidence/verdict.py} rules on.
 */
@EnabledIfSystemProperty(named = "er.measure.packing", matches = "true")
@Isolated("timing and JVM-wide JFR: nothing else runs in this JVM meanwhile")
class PackingCostMeasurement {

    private static final int WARMUP = Integer.getInteger("er.measure.warmup", 30);
    private static final int SAMPLES = Integer.getInteger("er.measure.samples", 30);
    private static final int TRACED = 10;
    private static final Integer[] LIMITS = {null, 30_000, 12_000, 6_000, 3_000};
    static final String PACK = "RelatedContextPacker::pack";
    static final String TO_JSON = "ResponseJson::toJson";
    static final String COMPACT = "ResponseJson::compact";
    static final List<String> FILTERS = List.of(
            "io.effective.retrieval.core.runtime.context.RelatedContextPacker::pack",
            "io.effective.retrieval.core.runtime.output.ResponseJson::toJson",
            "io.effective.retrieval.core.runtime.output.ResponseJson::compact");

    /** {shape, tool, args}: 452's S1/S2 and A1, so R3 reads the same calls 452 measured. */
    private static final String[][] SYNTHETIC = {
            {"S1", "search_artifacts", "{\"query\":\"C7\"}"},
            {"S2", "search_artifacts", "{\"query\":\"count\"}"},
            {"A1", "assemble_related_context", "{\"prompt\":\"change C7 m\"}"}};
    private static final String[][] REPO = {
            {"S1", "search_artifacts", "{\"query\":\"Lucene\"}"},
            {"S2", "search_artifacts", "{\"query\":\"index\"}"},
            {"A1", "assemble_related_context", "{\"prompt\":\"change LuceneArtifactSearch probe\"}"}};

    @TempDir
    Path dir;

    @Test
    void measure() throws Exception {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        assertThat(threads.isThreadAllocatedMemorySupported()).as("allocation counter").isTrue();
        if (!threads.isThreadAllocatedMemoryEnabled()) {
            threads.setThreadAllocatedMemoryEnabled(true);
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("feature", "453-packing-allocation");
        report.put("head", System.getProperty("er.measure.head", "unknown"));
        report.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        report.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch"));
        report.put("cpus", Runtime.getRuntime().availableProcessors());
        report.put("jvmInputArguments", ManagementFactory.getRuntimeMXBean().getInputArguments());
        report.put("warmup", WARMUP);
        report.put("samples", SAMPLES);
        report.put("traced", TRACED);
        List<Map<String, Object>> corpora = new ArrayList<>();
        Path synthetic = dir.resolve("c2000");
        ServingVerificationHarness.corpus(synthetic, 2000);
        corpora.add(corpus("synthetic-2000", ServingVerificationHarness.indexedGateway(synthetic), SYNTHETIC,
                List.of()));
        Path reactor = Path.of(System.getProperty("er.reactor.root", ".")).toAbsolutePath().normalize();
        Path repo = dir.resolve("repo-6");
        List<String> skipped = SearchStoredFieldCostMeasurement.copyModules(reactor, repo,
                SearchStoredFieldCostMeasurement.REPO_6);
        corpora.add(corpus("repo-6", ServingVerificationHarness.indexedGateway(repo), REPO, skipped));
        report.put("corpora", corpora);
        Path out = Path.of(System.getProperty("er.measure.out", "target/packing-cost.json"));
        Files.createDirectories(out.toAbsolutePath().getParent());
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(out.toFile(), report);
        System.out.println("453 measurement written to " + out.toAbsolutePath());
    }

    private Map<String, Object> corpus(String name, McpToolGateway gateway, String[][] calls, List<String> skipped)
            throws Exception {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("corpus", name);
        c.put("skippedModules", skipped);
        String prompt = calls[2][2].substring(0, calls[2][2].length() - 1);
        List<Map<String, Object>> sweep = new ArrayList<>();
        for (Integer limit : LIMITS) {
            String args = limit == null ? calls[2][2] : prompt + ",\"maxResponseSize\":" + limit + "}";
            sweep.add(sweepRow(gateway, limit, args));
        }
        c.put("sweep", sweep);
        List<Map<String, Object>> allocation = new ArrayList<>();
        for (String[] call : calls) {
            allocation.add(allocation(gateway, call));
        }
        c.put("allocation", allocation);
        return c;
    }

    private Map<String, Object> sweepRow(McpToolGateway gateway, Integer limit, String args) throws Exception {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("maxResponseSize", limit);
        r.put("args", args);
        JsonNode once = ServingVerificationHarness.call(gateway, "assemble_related_context", args);
        assertThat(once.has("error")).as(args + ": " + once).isFalse();
        r.put("responseBytes", once.toString().getBytes(StandardCharsets.UTF_8).length);
        for (int i = 0; i < WARMUP; i++) {
            ServingVerificationHarness.call(gateway, "assemble_related_context", args);
        }
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long[] wall = new long[SAMPLES];
        long[] alloc = new long[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            long a0 = threads.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            ServingVerificationHarness.call(gateway, "assemble_related_context", args);
            wall[i] = (System.nanoTime() - t0) / 1_000;
            alloc[i] = threads.getCurrentThreadAllocatedBytes() - a0;
        }
        r.put("warmMicros", SearchStoredFieldCostMeasurement.stats(wall));
        r.put("allocatedBytes", SearchStoredFieldCostMeasurement.stats(alloc));
        MethodTrace.Result trace = MethodTrace.trace(dir, FILTERS, TRACED,
                () -> ServingVerificationHarness.call(gateway, "assemble_related_context", args));
        double packUs = trace.nanos(PACK) / 1_000.0 / TRACED;
        double tracedWallUs = trace.wallNanos() / 1_000.0 / TRACED;
        r.put("packCallsPerCall", (double) trace.count(PACK) / TRACED);
        r.put("packMicrosPerCall", SearchStoredFieldCostMeasurement.round(packUs));
        r.put("toJsonInPackPerCall", (double) trace.nestedCount(PACK, TO_JSON) / TRACED);
        r.put("toJsonInPackMicrosPerCall",
                SearchStoredFieldCostMeasurement.round(trace.nestedNanos(PACK, TO_JSON) / 1_000.0 / TRACED));
        r.put("toJsonPerCall", (double) trace.count(TO_JSON) / TRACED);
        r.put("compactInPackPerCall", (double) trace.nestedCount(PACK, COMPACT) / TRACED);
        r.put("tracedWallMicrosPerCall", SearchStoredFieldCostMeasurement.round(tracedWallUs));
        r.put("packShare", SearchStoredFieldCostMeasurement.round(packUs / tracedWallUs));
        AllocationAttribution.Sampled sampled = AllocationAttribution.sample(dir, TRACED,
                PackingCostMeasurement.class.getSimpleName(), List.of(AllocationAttribution.PACK),
                () -> ServingVerificationHarness.call(gateway, "assemble_related_context", args));
        r.put("packAllocShare", SearchStoredFieldCostMeasurement.round(sampled.share(AllocationAttribution.PACK)));
        r.put("allocSamples", sampled.samples());
        r.put("allocTruncatedShare", SearchStoredFieldCostMeasurement.round(
                sampled.total() == 0 ? 0 : (double) sampled.truncated() / sampled.total()));
        return r;
    }

    private Map<String, Object> allocation(McpToolGateway gateway, String[] call) throws Exception {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("shape", call[0]);
        r.put("tool", call[1]);
        r.put("args", call[2]);
        for (int i = 0; i < WARMUP; i++) {
            ServingVerificationHarness.call(gateway, call[1], call[2]);
        }
        AllocationAttribution.Sampled s = AllocationAttribution.sample(dir, TRACED,
                PackingCostMeasurement.class.getSimpleName(),
                List.of(AllocationAttribution.PROBE, AllocationAttribution.PACK),
                () -> ServingVerificationHarness.call(gateway, call[1], call[2]));
        r.put("samples", s.samples());
        r.put("totalWeight", s.total());
        r.put("probeShare", SearchStoredFieldCostMeasurement.round(s.share(AllocationAttribution.PROBE)));
        r.put("packShare", SearchStoredFieldCostMeasurement.round(s.share(AllocationAttribution.PACK)));
        r.put("harnessWeight", s.harness());
        r.put("truncatedWeight", s.truncated());
        r.put("firstSampleDroppedWeight", s.firstSampleDropped());
        r.put("maxDepth", s.maxDepth());
        r.put("topFirstFrames", s.topFirstFrames());
        return r;
    }
}
