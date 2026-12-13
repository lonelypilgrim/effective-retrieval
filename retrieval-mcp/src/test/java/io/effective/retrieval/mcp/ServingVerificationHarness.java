package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

/**
 * Feature 450 (NEW-02, SCH-03): a generated Java corpus served through the real MCP call path
 * ({@link McpServerMain#serve}), plus a JDK 25 JFR {@code jdk.MethodTrace} counter for the verification
 * methods one served call invokes. Counting is attributed by THREAD: {@code serve} handles a frame
 * synchronously on its caller, so an invocation on any other thread (a background index job of this or
 * another test) is not this call's work.
 */
final class ServingVerificationHarness {

    /**
     * The counted methods, keyed by the short name used in the pins and the evidence. Feature 451 added
     * {@code generationRead}: the streaming generation reader inspection uses instead of a full bind.
     */
    static final Map<String, String> METHODS = methods();

    /** The served calls measured: tool name and argument object. */
    static final List<String[]> CALLS = List.of(
            new String[] {"get_artifact", "{\"artifactId\":\"java.class:demo.p0.C7\"}"},
            new String[] {"search_artifacts", "{\"query\":\"C7\"}"},
            new String[] {"traverse", "{\"fromArtifactId\":\"java.class:demo.p0.C7\"}"},
            new String[] {"impact", "{\"artifactId\":\"java.class:demo.p0.C7\"}"},
            new String[] {"assemble_related_context", "{\"prompt\":\"change C7 m\"}"},
            new String[] {"manage_project_index", "{\"action\":\"inspect\"}"});

    private ServingVerificationHarness() {
    }

    private static Map<String, String> methods() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("inspect", "io.effective.retrieval.core.runtime.index.GenerationPublication::inspectWorkspace");
        m.put("receiptLoad", "io.effective.retrieval.core.runtime.index.GenerationPublication::load");
        m.put("manifestLoad", "io.effective.retrieval.core.runtime.index.IndexingManifestStore::load");
        m.put("readLatestCommit", "org.apache.lucene.index.SegmentInfos::readLatestCommit");
        m.put("peekGenerations", "io.effective.retrieval.graph.snapshot.GraphSnapshotStore::peekGenerations");
        m.put("generationRead", "io.effective.retrieval.core.runtime.index.IndexingManifestStore::generationId");
        return m;
    }

    /** Writes a Maven project of {@code classes} classes, 50 per package, each calling the next. */
    static void corpus(Path root, int classes) throws IOException {
        Files.createDirectories(root);
        Files.writeString(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId>"
                + "<artifactId>a</artifactId><version>1</version></project>");
        for (int i = 0; i < classes; i++) {
            int next = (i + 1) % classes;
            Path file = root.resolve("src/main/java/demo/p" + i / 50 + "/C" + i + ".java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "package demo.p" + i / 50 + ";\n\nimport demo.p" + next / 50 + ".C" + next + ";\n\n"
                    + "public class C" + i + " {\n    private int count;\n\n"
                    + "    public void m() {\n        count++;\n        new C" + next + "().m();\n    }\n\n"
                    + "    public int count() {\n        return count;\n    }\n}\n");
        }
    }

    /** A fresh advanced gateway over the production plugin set, indexed through manage_project_index. */
    static McpToolGateway indexedGateway(Path root) throws Exception {
        McpToolGateway gateway = gateway();
        JsonNode submitted = call(gateway, "manage_project_index",
                "{\"action\":\"reindex\",\"projectRoot\":\"" + json(root.toString()) + "\"}");
        if (!submitted.hasNonNull("jobId")) {
            throw new AssertionError("reindex was not accepted: " + submitted);
        }
        for (int attempt = 0; attempt < 1200; attempt++) {
            JsonNode status = call(gateway, "manage_project_index", "{\"action\":\"inspect\"}");
            if ("SUCCEEDED".equals(status.path("state").textValue())) {
                return gateway;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("index did not succeed within 120 s");
    }

    /** A fresh gateway with no project bound yet: the cold-call starting point. */
    static McpToolGateway gateway() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        return McpServerMain.gatewayWithRuntimeFactory(RetrievalRuntimeFactory.withPlugins(plugins), true);
    }

    /** One {@code tools/call} through {@code serve}; returns the tool's content object. */
    static JsonNode call(McpToolGateway gateway, String tool, String args) throws Exception {
        String frame = McpEntrypointFixture.frame("{\"jsonrpc\":\"2.0\",\"id\":\"m\",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "}}");
        return McpEntrypointFixture.toolCallContent(McpEntrypointFixture.responses(
                McpEntrypointFixture.invoke(gateway, frame).stdout()).get(0));
    }

    /** Counts of the five methods invoked during {@code action}; on this thread only, unless {@code anyThread}. */
    static Map<String, Long> count(Path scratch, boolean anyThread, ThrowingRunnable action) throws Exception {
        return count(scratch, anyThread, METHODS, action);
    }

    /**
     * Feature 495 (T008): counts of {@code methods} (short key to {@code Type::method}) invoked during {@code action},
     * for counters other than the six pinned verification methods -- e.g. the manifest bind and parse themselves.
     */
    static Map<String, Long> count(Path scratch, boolean anyThread, Map<String, String> methods, ThrowingRunnable action)
            throws Exception {
        return trace(scratch, anyThread, 1, methods, action).counts();
    }

    /**
     * What {@code calls} back-to-back runs of {@code action} did, traced on this thread (unless {@code anyThread}):
     * total counts, the summed in-situ duration of every inspection, the summed duration of the commit reads
     * NOT nested inside an inspection (the search path's own stamp and candidate checks), and the wall time
     * of the calls inside the same recording -- so the share needs no out-of-context unit cost.
     */
    static Trace trace(Path scratch, boolean anyThread, int calls, ThrowingRunnable action) throws Exception {
        return trace(scratch, anyThread, calls, METHODS, action);
    }

    static Trace trace(Path scratch, boolean anyThread, int calls, Map<String, String> methods, ThrowingRunnable action)
            throws Exception {
        Map<String, Long> counts = new LinkedHashMap<>();
        methods.keySet().forEach(k -> counts.put(k, 0L));
        long self = Thread.currentThread().threadId();
        Path dump = Files.createTempFile(scratch, "trace", ".jfr");
        long wallNanos;
        try (Recording recording = new Recording()) {
            recording.enable("jdk.MethodTrace").with("filter", String.join(";", methods.values()))
                    .withoutStackTrace().withoutThreshold();
            recording.start();
            long t0 = System.nanoTime();
            for (int i = 0; i < calls; i++) {
                action.run();
            }
            wallNanos = System.nanoTime() - t0;
            recording.stop();
            recording.dump(dump);
        }
        List<long[]> inspections = new ArrayList<>();
        List<long[]> commits = new ArrayList<>();
        List<long[]> generationReads = new ArrayList<>();
        List<RecordedEvent> events;
        try {
            events = RecordingFile.readAllEvents(dump);
        } finally {
            Files.deleteIfExists(dump);
        }
        for (RecordedEvent event : events) {
            if (!event.getEventType().getName().equals("jdk.MethodTrace")
                    || !anyThread && event.getThread().getJavaThreadId() != self) {
                continue;
            }
            String key = keyOf(event.getValue("method"), methods);
            if (key == null) {
                continue;
            }
            counts.merge(key, 1L, Long::sum);
            long[] window = {nanos(event.getStartTime()), nanos(event.getEndTime())};
            if (key.equals("inspect")) {
                inspections.add(window);
            } else if (key.equals("readLatestCommit")) {
                commits.add(window);
            } else if (key.equals("generationRead")) {
                generationReads.add(window);
            }
        }
        // inspect(root) reads the generation BEFORE delegating to the counted three-argument form, so a
        // generation read outside every inspection window is still that inspection's work. Feature 451: a full
        // manifest load is NOT -- since 451 inspection never binds one, and 450's premise spike showed one such
        // load per cheap read was the tool body's own status (specs/451-.../evidence/premise-spike.txt).
        long inspectNanos = inspections.stream().mapToLong(w -> w[1] - w[0]).sum()
                + generationReads.stream().filter(m -> !nested(m, inspections)).mapToLong(w -> w[1] - w[0]).sum();
        long extraCommitNanos = commits.stream().filter(c -> !nested(c, inspections)).mapToLong(w -> w[1] - w[0]).sum();
        long extraCommits = commits.stream().filter(c -> !nested(c, inspections)).count();
        return new Trace(counts, extraCommits, inspectNanos / 1_000, extraCommitNanos / 1_000, wallNanos / 1_000, calls);
    }

    private static boolean nested(long[] window, List<long[]> outers) {
        return outers.stream().anyMatch(o -> o[0] <= window[0] && window[1] <= o[1]);
    }

    private static long nanos(java.time.Instant instant) {
        return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
    }

    /** One traced batch: totals over {@code calls} calls. */
    record Trace(Map<String, Long> counts, long extraCommitReads, long inspectMicros, long extraCommitMicros,
            long wallMicros, int calls) {
        double inspectionShare() {
            return wallMicros == 0 ? 0 : (double) inspectMicros / wallMicros;
        }

        double extraCommitShare() {
            return wallMicros == 0 ? 0 : (double) extraCommitMicros / wallMicros;
        }
    }

    /**
     * The short key of a traced method. {@code readLatestCommit(Directory)} delegates to
     * {@code readLatestCommit(Directory, int)}, so only the two-argument form is counted (one commit read).
     */
    private static String keyOf(RecordedMethod method, Map<String, String> methods) {
        String type = method.getType().getName();
        String name = method.getName();
        if (name.equals("inspectWorkspace")) {
            // Every inspection, whatever its entry point (inspect(root), inspect(root, manifest), status),
            // passes through the three-argument form exactly once; the outer overloads delegate to it.
            return method.getDescriptor().contains("ReceiptReader") ? "inspect" : null;
        }
        if (name.equals("readLatestCommit")) {
            return method.getDescriptor().endsWith("I)Lorg/apache/lucene/index/SegmentInfos;")
                    ? "readLatestCommit" : null;
        }
        for (Map.Entry<String, String> e : methods.entrySet()) {
            if (e.getValue().equals(type + "::" + name)) {
                return e.getKey();
            }
        }
        return null;
    }

    private static String json(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
