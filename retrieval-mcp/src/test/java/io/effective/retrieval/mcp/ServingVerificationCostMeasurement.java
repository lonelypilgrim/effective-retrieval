package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 450 (NEW-02, SCH-03, FR-002/FR-003): the opt-in measurement behind {@code evidence/measurements.json}.
 * Run with {@code -Der.measure=true} (optionally {@code -Der.measure.out=<file>},
 * {@code -Der.measure.sizes=50,500,2000}). Wall times and unit costs are taken with NO JFR recording active;
 * JFR is used only for the counts, which the always-on {@link ServingVerificationCountTest} pins.
 */
@EnabledIfSystemProperty(named = "er.measure", matches = "true")
@org.junit.jupiter.api.parallel.Isolated("timing: nothing else runs in this JVM meanwhile")
class ServingVerificationCostMeasurement {

    private static final int WARMUP = Integer.getInteger("er.measure.warmup", 100);
    private static final int SAMPLES = Integer.getInteger("er.measure.samples", 200);

    @TempDir
    Path dir;

    @Test
    void measure() throws Exception {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("feature", "450-serving-verification-cost");
        report.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        report.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch"));
        report.put("cpus", Runtime.getRuntime().availableProcessors());
        report.put("warmup", WARMUP);
        report.put("samples", SAMPLES);
        List<Map<String, Object>> corpora = new ArrayList<>();
        for (String size : System.getProperty("er.measure.sizes", "50,500,2000").split(",")) {
            corpora.add(corpus(Integer.parseInt(size.trim())));
        }
        report.put("corpora", corpora);
        report.put("manifestScaling", manifestScaling());
        Path out = Path.of(System.getProperty("er.measure.out", "target/serving-verification-cost.json"));
        Files.createDirectories(out.toAbsolutePath().getParent());
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(out.toFile(), report);
        System.out.println("450 measurement written to " + out.toAbsolutePath());
    }

    private Map<String, Object> corpus(int classes) throws Exception {
        Path root = dir.resolve("c" + classes);
        ServingVerificationHarness.corpus(root, classes);
        long t0 = System.nanoTime();
        McpToolGateway gateway = ServingVerificationHarness.indexedGateway(root);
        long indexMillis = (System.nanoTime() - t0) / 1_000_000;
        Path workspace = IndexingCoordinator.workspacePath(root);
        var manifest = new IndexingManifestStore().load(workspace.resolve("index-manifest.json")).orElseThrow();
        assertThat(manifest.kindCounts().get("java.class")).as("every generated class was indexed").isEqualTo(classes);

        Map<String, Object> c = new LinkedHashMap<>();
        c.put("classes", classes);
        c.put("indexMillis", indexMillis);
        c.put("manifestBytes", Files.size(workspace.resolve("index-manifest.json")));
        c.put("receiptBytes", Files.size(workspace.resolve("index-publication.json")));

        // Unit costs, called directly, warm, no recording.
        c.put("inspectUnitMicros", stats(() -> GenerationPublication.inspect(root)));
        c.put("commitReadUnitMicros", stats(() -> LuceneArtifactSearch.liveCommitGeneration(workspace)));

        Map<String, Object> tools = new LinkedHashMap<>();
        for (String[] call : ServingVerificationHarness.CALLS) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("coldMicros", cold(root, call));
            t.put("warmMicros", stats(() -> ServingVerificationHarness.call(gateway, call[0], call[1])));
            ServingVerificationHarness.Trace trace = ServingVerificationHarness.trace(dir, false, SAMPLES,
                    () -> ServingVerificationHarness.call(gateway, call[0], call[1]));
            Map<String, Object> perCall = new LinkedHashMap<>();
            trace.counts().forEach((k, v) -> perCall.put(k, (double) v / trace.calls()));
            t.put("countsPerCall", perCall);
            t.put("extraCommitReadsPerCall", (double) trace.extraCommitReads() / trace.calls());
            t.put("tracedWallMicrosPerCall", (double) trace.wallMicros() / trace.calls());
            t.put("inspectMicrosPerCall", (double) trace.inspectMicros() / trace.calls());
            t.put("extraCommitMicrosPerCall", (double) trace.extraCommitMicros() / trace.calls());
            t.put("inspectionShare", Math.round(trace.inspectionShare() * 1000) / 1000.0);
            t.put("extraCommitShare", Math.round(trace.extraCommitShare() * 1000) / 1000.0);
            tools.put(call[0], t);
        }
        c.put("tools", tools);
        return c;
    }

    /**
     * Diff-gate fold (Opus I1): the generated corpora never grow the one input an inspection parses -- the
     * manifest stays ~67 KB at every class count, while real indexes carry several hundred KB of plugin
     * statuses, diagnostics and framework selections. This axis grows the manifest ITSELF: the 50-class
     * corpus's manifest is padded with copies of its own (valid) {@code pluginStatuses} entries to the target
     * sizes, {@code generationId} untouched, and the served cheap reads are re-measured warm and in situ.
     * Supplementary to FR-004 (which names class-count corpora); reported, not re-ruled.
     */
    private List<Map<String, Object>> manifestScaling() throws Exception {
        Path root = dir.resolve("manifest-axis");
        ServingVerificationHarness.corpus(root, 50);
        McpToolGateway gateway = ServingVerificationHarness.indexedGateway(root);
        Path manifestFile = IndexingCoordinator.workspacePath(root).resolve("index-manifest.json");
        ObjectMapper json = new ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode original =
                (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(manifestFile.toFile());
        String generation = original.path("generationId").textValue();
        com.fasterxml.jackson.databind.node.ArrayNode statuses =
                (com.fasterxml.jackson.databind.node.ArrayNode) original.path("pluginStatuses");
        assertThat(statuses.size()).as("the manifest has plugin statuses to copy").isPositive();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (long target : new long[] {0, 750_000, 2_000_000}) {
            com.fasterxml.jackson.databind.node.ObjectNode padded = original.deepCopy();
            com.fasterxml.jackson.databind.node.ArrayNode list =
                    (com.fasterxml.jackson.databind.node.ArrayNode) padded.path("pluginStatuses");
            while (json.writeValueAsBytes(padded).length < target) {
                for (int i = 0; i < statuses.size(); i++) {
                    list.add(statuses.get(i).deepCopy());
                }
            }
            Path tmp = manifestFile.resolveSibling("index-manifest.json.450tmp");
            json.writeValue(tmp.toFile(), padded);
            Files.move(tmp, manifestFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            var state = GenerationPublication.inspect(root);
            assertThat(state.incomplete()).as("a padded manifest still verifies").isFalse();
            assertThat(state.generation()).isEqualTo(generation);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("manifestBytes", Files.size(manifestFile));
            row.put("pluginStatusEntries", list.size());
            row.put("inspectUnitMicros", stats(() -> GenerationPublication.inspect(root)));
            // Feature 495 (spec gate r1, Important 2): search_artifacts is measured on this axis too. Feature 450
            // skipped it without a recorded reason (881d08210); 495 T002 found it serves a padded manifest.
            for (String[] call : ServingVerificationHarness.CALLS.subList(0, 4)) {
                var probe = ServingVerificationHarness.call(gateway, call[0], call[1]);
                assertThat(probe.has("error")).as(call[0] + " on a padded manifest failed: " + probe).isFalse();
                assertThat(probe.toString()).as(call[0] + " served the probed artifact").contains("demo.p0.C7");
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("warmMicros", stats(() -> ServingVerificationHarness.call(gateway, call[0], call[1])));
                ServingVerificationHarness.Trace trace = ServingVerificationHarness.trace(dir, false, SAMPLES,
                        () -> ServingVerificationHarness.call(gateway, call[0], call[1]));
                t.put("inspectMicrosPerCall", (double) trace.inspectMicros() / trace.calls());
                t.put("inspectionShare", Math.round(trace.inspectionShare() * 1000) / 1000.0);
                t.put("inspectPerCall", (double) trace.counts().get("inspect") / trace.calls());
                // Diff-gate round 2 (Opus O2): padding pluginStatuses also fails matchesPluginVersions; record the
                // manifest loads so "no extra non-inspection load" is measured, not inferred.
                t.put("manifestLoadPerCall", (double) trace.counts().get("manifestLoad") / trace.calls());
                t.put("generationReadPerCall", (double) trace.counts().get("generationRead") / trace.calls());
                row.put(call[0], t);
            }
            rows.add(row);
        }
        return rows;
    }

    /**
     * First call of this tool on a fresh gateway. Binding needs a reindex call, which NOOPs on the unchanged
     * tree; the timed call is then the first served read (fresh readers, lazily loaded graph, cold JIT paths).
     */
    private static long cold(Path root, String[] call) throws Exception {
        McpToolGateway fresh = ServingVerificationHarness.indexedGateway(root);
        long t0 = System.nanoTime();
        var out = ServingVerificationHarness.call(fresh, call[0], call[1]);
        long micros = (System.nanoTime() - t0) / 1_000;
        assertThat(out.has("error")).as(call[0] + " cold call failed: " + out).isFalse();
        return micros;
    }

    private static Map<String, Object> stats(ServingVerificationHarness.ThrowingRunnable action) throws Exception {
        for (int i = 0; i < WARMUP; i++) {
            action.run();
        }
        long[] micros = new long[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            long t0 = System.nanoTime();
            action.run();
            micros[i] = (System.nanoTime() - t0) / 1_000;
        }
        Arrays.sort(micros);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("median", micros[SAMPLES / 2]);
        s.put("p90", micros[(int) (SAMPLES * 0.9)]);
        s.put("min", micros[0]);
        s.put("max", micros[SAMPLES - 1]);
        return s;
    }
}
