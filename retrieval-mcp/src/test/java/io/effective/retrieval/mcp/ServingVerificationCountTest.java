package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 450 (NEW-02, SCH-03, FR-001): the exact verification work ONE warm served call does, counted
 * through the real MCP path with JFR {@code jdk.MethodTrace} on the serving thread. This pins the counts
 * {@code evidence/measurements.json} prices; a change to verification work must update it deliberately
 * (and re-run the opt-in measurement), not drift silently.
 *
 * <p>Pin order per tool: inspect, receiptLoad, manifestLoad, readLatestCommit, peekGenerations, generationRead.
 * Feature 451 moved manifestLoad (two full binds per read removed) and added generationRead, deliberately.
 */
@Isolated("JFR method tracing is JVM-wide; the thread filter is the attribution, isolation keeps it quiet")
class ServingVerificationCountTest {

    private static final Map<String, long[]> PINS = pins();

    /** Commit reads NOT nested in an inspection (the search path's own stamp/candidate checks), per call. */
    // Feature 533 (FR-010): search_artifacts reads RetrievalService.status() once per call for its degraded state,
    // the read every other freshness-carrying tool already pays: one more commit read outside an inspection (8 -> 9).
    private static final Map<String, Long> EXTRA_COMMITS = Map.of("get_artifact", 3L, "search_artifacts", 9L,
            "traverse", 2L, "impact", 4L, "assemble_related_context", 3L, "manage_project_index", 0L);

    /**
     * Feature 451 (FR-004): inspections per call entered through {@code inspect(root, manifest)}, whose caller
     * already holds a bound manifest and so does no generation read. From the premise spike's callers: the
     * body's own status inspection on every read (ManifestStatusReader), and mpi's manifest-derived status.
     * Every other inspection enters through inspect(root) / inspectWorkspace(workspace) and reads the
     * generation exactly once.
     */
    // Feature 533: search_artifacts' status() read is one more status inspection over a bound manifest (2 -> 3).
    private static final Map<String, Long> INSPECT_WITH_MANIFEST = Map.of("get_artifact", 1L,
            "search_artifacts", 3L, "traverse", 1L, "impact", 1L, "assemble_related_context", 1L,
            "manage_project_index", 1L);

    @TempDir
    static Path dir;

    private static McpToolGateway gateway;

    private static Path root;

    private static Map<String, long[]> pins() {
        Map<String, long[]> m = new LinkedHashMap<>();
        m.put("get_artifact", new long[] {3, 6, 1, 6, 3, 2});
        // Feature 533 (FR-010): {4, 8, 2, 12, 5, 2} plus one status() inspection over a bound manifest per call,
        // the read the degraded state comes from. Its latency is priced by 533's SC-006 measurement (T028).
        m.put("search_artifacts", new long[] {5, 10, 3, 14, 6, 2});
        m.put("traverse", new long[] {3, 6, 1, 5, 4, 2});
        m.put("impact", new long[] {3, 6, 1, 7, 4, 2});
        m.put("assemble_related_context", new long[] {3, 6, 1, 6, 5, 2});
        m.put("manage_project_index", new long[] {1, 2, 1, 1, 1, 0});
        return m;
    }

    @BeforeAll
    static void serve() throws Exception {
        root = dir.resolve("corpus");
        ServingVerificationHarness.corpus(root, 60);
        gateway = ServingVerificationHarness.indexedGateway(root);
        for (String[] call : ServingVerificationHarness.CALLS) {
            ServingVerificationHarness.call(gateway, call[0], call[1]); // warm: readers, graph, caches loaded
        }
    }

    @Test
    void eachServedCallDoesThePinnedVerificationWork() throws Exception {
        Map<String, Map<String, Long>> observed = new LinkedHashMap<>();
        Map<String, Long> extra = new LinkedHashMap<>();
        for (String[] call : ServingVerificationHarness.CALLS) {
            JsonNode[] out = new JsonNode[1];
            ServingVerificationHarness.Trace trace = ServingVerificationHarness.trace(dir, false, 1,
                    () -> out[0] = ServingVerificationHarness.call(gateway, call[0], call[1]));
            assertSucceeded(call[0], out[0]);
            observed.put(call[0], trace.counts());
            extra.put(call[0], trace.extraCommitReads());
        }
        System.out.println("450 observed extra commit reads " + extra);
        // Spec gate round 2 (agy): the nested-window split is what prices SCH-03, so it is pinned too.
        assertThat(extra).isEqualTo(EXTRA_COMMITS);
        // Feature 451 (FR-004) replaces 450's manifestLoad == inspect: the harness now prices a generation read
        // outside every inspection window as that inspection's work, which is right only while each
        // generation read belongs to exactly one inspect(root) -- asserted, not assumed.
        observed.forEach((tool, counts) -> assertThat(counts.get("generationRead")).as(tool + " generation reads")
                .isEqualTo(counts.get("inspect") - INSPECT_WITH_MANIFEST.get(tool)));
        System.out.println("450 observed counts " + observed);
        for (Map.Entry<String, long[]> pin : PINS.entrySet()) {
            assertThat(observed.get(pin.getKey()).values()).as(pin.getKey() + " "
                    + ServingVerificationHarness.METHODS.keySet()).containsExactly(box(pin.getValue()));
        }
    }

    @Test
    void onTheServedCorpusTheGenerationReaderEqualsTheFullBind() {
        var store = new io.effective.retrieval.core.runtime.index.IndexingManifestStore();
        Path manifest = io.effective.retrieval.core.runtime.index.IndexingCoordinator.manifestPath(root);
        String bound = store.load(manifest).orElseThrow().generationId();

        assertThat(bound).as("the served corpus has a generation").isNotBlank();
        assertThat(store.generationId(manifest)).as("feature 451 parity on a real index").isEqualTo(bound);
    }

    @Test
    void theThreadFilterOnlyRemovesWorkOffTheServingThread() throws Exception {
        String[] call = ServingVerificationHarness.CALLS.get(0);
        Map<String, Long> any = ServingVerificationHarness.count(dir, true,
                () -> ServingVerificationHarness.call(gateway, call[0], call[1]));
        Map<String, Long> self = ServingVerificationHarness.count(dir, false,
                () -> ServingVerificationHarness.call(gateway, call[0], call[1]));

        assertThat(self.get("inspect")).as("the filter keeps the call's own work").isPositive();
        for (String key : ServingVerificationHarness.METHODS.keySet()) {
            assertThat(any.get(key)).as(key).isGreaterThanOrEqualTo(self.get(key));
        }
    }

    @Test
    void verificationOnAnotherThreadIsNotAttributedToTheCall() throws Exception {
        Runnable elsewhere = () -> io.effective.retrieval.core.runtime.index.GenerationPublication.inspect(root);
        ServingVerificationHarness.ThrowingRunnable offThread = () -> {
            Thread other = new Thread(elsewhere, "450-negative-control");
            other.start();
            other.join();
        };

        assertThat(ServingVerificationHarness.count(dir, false, offThread).get("inspect"))
                .as("another thread's inspection is excluded").isZero();
        assertThat(ServingVerificationHarness.count(dir, true, offThread).get("inspect"))
                .as("and it really ran inside the window").isEqualTo(1);
    }

    private static void assertSucceeded(String tool, JsonNode out) {
        assertThat(out.has("error")).as(tool + " failed: " + out).isFalse();
        if (tool.equals("assemble_related_context")) {
            assertThat(out.size()).as("assemble_related_context returned a packet, not an empty object").isPositive();
        } else if (!tool.equals("manage_project_index")) {
            assertThat(out.toString()).as(tool + " served the probed artifact").contains("demo.p0.C7");
        }
    }

    private static Long[] box(long[] values) {
        Long[] boxed = new Long[values.length];
        for (int i = 0; i < values.length; i++) {
            boxed[i] = values[i];
        }
        return boxed;
    }
}
