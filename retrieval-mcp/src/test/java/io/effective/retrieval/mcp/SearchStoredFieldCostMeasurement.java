package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 452 (SCH-04, SCH-08; FR-001..FR-004): what Lucene stored-document loading costs a warm served search
 * and assemble, by corpus size and query shape; what a field selector could remove per document; and how the
 * {@code LuceneArtifactSearch} monitor behaves when a LIBRARY caller searches one project from several threads
 * (no shipped surface does: {@code McpServerMain.serve} is sequential). Opt-in; writes the JSON
 * {@code evidence/verdict.py} rules on.
 */
@EnabledIfSystemProperty(named = "er.measure.search", matches = "true")
@org.junit.jupiter.api.parallel.Isolated("timing: nothing else runs in this JVM meanwhile")
class SearchStoredFieldCostMeasurement {

    private static final int WARMUP = Integer.getInteger("er.measure.warmup", 30);
    private static final int SAMPLES = Integer.getInteger("er.measure.samples", 50);
    private static final int TRACED = 10;

    /** The 16 fields {@code LuceneArtifactSearch.result(...)} reads, written here, not read from production. */
    static final List<String> RESULT_FIELDS = List.of("id", "name", "qualifiedName", "nameNormalized",
            "qualifiedNameNormalized", "sourceLocation", "kind", "module", "rangePrecision", "coordinateSource",
            "pathRelative", "startLine", "endLine", "attr.role", "confidence", "testScope");
    static final List<String> PREDICATE_FIELDS = List.of("name", "nameNormalized", "qualifiedNameNormalized");
    /** Written only when a role classifier fires; kept in the set, exempt from the occurrence assertion. */
    private static final Set<String> OPTIONAL_FIELDS = Set.of("attr.role");

    private static final String[][] SYNTHETIC_CALLS = {
            {"S1", "search_artifacts", "{\"query\":\"C7\"}"},
            {"S2", "search_artifacts", "{\"query\":\"count\"}"},
            {"S3", "search_artifacts", "{\"query\":\"C1*\"}"},
            {"S4", "search_artifacts", "{\"query\":\"public void m count\"}"},
            {"A1", "assemble_related_context", "{\"prompt\":\"change C7 m\"}"}};
    private static final String[][] REPO_CALLS = {
            {"S1", "search_artifacts", "{\"query\":\"Lucene\"}"},
            {"S2", "search_artifacts", "{\"query\":\"index\"}"},
            {"S3", "search_artifacts", "{\"query\":\"Search*\"}"},
            {"S4", "search_artifacts", "{\"query\":\"verified read generation\"}"},
            {"A1", "assemble_related_context", "{\"prompt\":\"change LuceneArtifactSearch probe\"}"}};
    private static final List<String> REPO_3 = List.of("retrieval-core-runtime", "retrieval-index-lucene",
            "retrieval-mcp");
    static final List<String> REPO_6 = List.of("retrieval-core-runtime", "retrieval-index-lucene",
            "retrieval-mcp", "retrieval-core-api", "retrieval-cli", "retrieval-plugin-java-source");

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
        report.put("feature", "452-search-stored-fields-contention");
        report.put("head", System.getProperty("er.measure.head", "unknown"));
        report.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        report.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch"));
        report.put("cpus", Runtime.getRuntime().availableProcessors());
        report.put("warmup", WARMUP);
        report.put("samples", SAMPLES);
        report.put("traced", TRACED);
        List<Map<String, Object>> corpora = new ArrayList<>();
        McpToolGateway largest = null;
        for (int classes : new int[] {50, 500, 2000}) {
            Path root = dir.resolve("c" + classes);
            ServingVerificationHarness.corpus(root, classes);
            McpToolGateway gateway = ServingVerificationHarness.indexedGateway(root);
            corpora.add(corpus("synthetic-" + classes, root, gateway, SYNTHETIC_CALLS, List.of()));
            largest = gateway;
        }
        Path reactor = Path.of(System.getProperty("er.reactor.root", ".")).toAbsolutePath().normalize();
        for (Map.Entry<String, List<String>> repo : Map.of("repo-3", REPO_3, "repo-6", REPO_6).entrySet().stream()
                .sorted(Map.Entry.comparingByKey()).toList()) {
            Path root = dir.resolve(repo.getKey());
            List<String> skipped = copyModules(reactor, root, repo.getValue());
            McpToolGateway gateway = ServingVerificationHarness.indexedGateway(root);
            corpora.add(corpus(repo.getKey(), root, gateway, REPO_CALLS, skipped));
        }
        report.put("corpora", corpora);
        report.put("contention", contention(largest));
        Path out = Path.of(System.getProperty("er.measure.out", "target/search-stored-field-cost.json"));
        Files.createDirectories(out.toAbsolutePath().getParent());
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(out.toFile(), report);
        System.out.println("452 measurement written to " + out.toAbsolutePath());
    }

    private Map<String, Object> corpus(String name, Path root, McpToolGateway gateway, String[][] calls,
            List<String> skipped) throws Exception {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("corpus", name);
        c.put("skippedModules", skipped);
        Map<String, Object> fieldSets = fieldSets(root);
        c.put("fieldSets", fieldSets);
        double fullUsPerDoc = (double) fieldSets.get("fullUsPerDocMedian");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String[] call : calls) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("shape", call[0]);
            r.put("tool", call[1]);
            r.put("args", call[2]);
            JsonNode once = ServingVerificationHarness.call(gateway, call[1], call[2]);
            assertThat(once.has("error")).as(name + " " + call[2] + ": " + once).isFalse();
            r.putAll(rows(once));
            for (int i = 0; i < WARMUP; i++) {
                ServingVerificationHarness.call(gateway, call[1], call[2]);
            }
            long[] wall = new long[SAMPLES];
            long[] alloc = new long[SAMPLES];
            com.sun.management.ThreadMXBean threads =
                    (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
            for (int i = 0; i < SAMPLES; i++) {
                long a0 = threads.getCurrentThreadAllocatedBytes();
                long t0 = System.nanoTime();
                ServingVerificationHarness.call(gateway, call[1], call[2]);
                wall[i] = (System.nanoTime() - t0) / 1_000;
                alloc[i] = threads.getCurrentThreadAllocatedBytes() - a0;
            }
            r.put("warmMicros", stats(wall));
            r.put("allocatedBytes", stats(alloc));
            SearchStoredFieldTrace.Trace trace = SearchStoredFieldTrace.trace(dir, TRACED,
                    () -> ServingVerificationHarness.call(gateway, call[1], call[2]));
            double loads = trace.perCall(trace.loads());
            r.put("loadsPerCall", loads);
            Map<String, Double> bySite = new TreeMap<>();
            trace.bySite().forEach((k, v) -> bySite.put(k, trace.perCall(v)));
            r.put("loadsBySitePerCall", bySite);
            r.put("byDescriptor", trace.byDescriptor());
            r.put("storedMicrosPerCall", trace.perCall(trace.storedNanos()) / 1_000);
            r.put("tracedWallMicrosPerCall", trace.perCall(trace.wallNanos()) / 1_000);
            r.put("tracedShare", round(trace.share()));
            long medianWall = ((Number) ((Map<?, ?>) r.get("warmMicros")).get("median")).longValue();
            r.put("correctedShare", round(loads * fullUsPerDoc / medianWall));
            rows.add(r);
        }
        c.put("calls", rows);
        return c;
    }

    /** Response rows (whichever top-level array carries them) and the page total when the response has one. */
    private static Map<String, Object> rows(JsonNode out) {
        Map<String, Object> m = new LinkedHashMap<>();
        // "data" (the paged search rows) was added after the formal 452 run, which therefore recorded rows only for
        // assemble; rows are context, no rule reads them (evidence/verdict.md, doc "Known gaps").
        for (String field : List.of("data", "results", "rankedResources", "files", "artifacts", "relatedArtifacts",
                "items")) {
            if (out.path(field).isArray()) {
                m.put("rowsField", field);
                m.put("rows", out.path(field).size());
                break;
            }
        }
        JsonNode total = out.path("pageInfo").path("total");
        m.put("pageTotal", total.isNumber() ? total.asLong() : null);
        return m;
    }

    /** FR-003: per-document cost of sequential passes over the whole index, three field sets. */
    private static Map<String, Object> fieldSets(Path root) throws Exception {
        Path index = root.resolve(".effective-retrieval/lucene/artifacts");
        assertThat(index).as("artifact index directory").isDirectory();
        Map<String, Object> m = new LinkedHashMap<>();
        try (FSDirectory directory = FSDirectory.open(index); DirectoryReader reader = DirectoryReader.open(directory)) {
            int docs = reader.maxDoc();
            m.put("documents", docs);
            Map<String, Long> chars = new TreeMap<>();
            StoredFields all = reader.storedFields();
            for (int i = 0; i < docs; i++) {
                for (IndexableField f : all.document(i).getFields()) {
                    chars.merge(f.name(), f.stringValue() == null ? 0L : f.stringValue().length(), Long::sum);
                }
            }
            m.put("fieldChars", chars);
            List<String> absent = RESULT_FIELDS.stream().filter(f -> !chars.containsKey(f)).toList();
            m.put("absentResultFields", absent);
            assertThat(absent).as("listed fields exist in the index").isSubsetOf(OPTIONAL_FIELDS);
            Map<String, List<Double>> rounds = new LinkedHashMap<>();
            for (int round = 0; round < 3; round++) {
                rounds.computeIfAbsent("full", k -> new ArrayList<>()).add(pass(reader, null));
                rounds.computeIfAbsent("result", k -> new ArrayList<>()).add(pass(reader, Set.copyOf(RESULT_FIELDS)));
                rounds.computeIfAbsent("predicate", k -> new ArrayList<>())
                        .add(pass(reader, Set.copyOf(PREDICATE_FIELDS)));
            }
            m.put("usPerDocRounds", rounds);
            m.put("fullUsPerDocMedian", median(rounds.get("full")));
            m.put("resultUsPerDocMedian", median(rounds.get("result")));
            m.put("predicateUsPerDocMedian", median(rounds.get("predicate")));
        }
        return m;
    }

    private static double pass(DirectoryReader reader, Set<String> fields) throws Exception {
        int docs = reader.maxDoc();
        long sink = 0;
        long t0 = System.nanoTime();
        for (int rep = 0; rep < 20; rep++) {
            StoredFields stored = reader.storedFields();
            for (int i = 0; i < docs; i++) {
                sink += (fields == null ? stored.document(i) : stored.document(i, fields)).getFields().size();
            }
        }
        long nanos = System.nanoTime() - t0;
        assertThat(sink).isPositive();
        return round(nanos / 1_000.0 / 20 / docs);
    }

    /** FR-004: 200 calls of S1 in total, split evenly over 1, 2 and 4 threads on one gateway; three repeats. */
    private List<Map<String, Object>> contention(McpToolGateway gateway) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int threads : new int[] {1, 2, 4}) {
            for (int repeat = 0; repeat < 3; repeat++) {
                rows.add(contend(gateway, threads, repeat));
            }
        }
        return rows;
    }

    private Map<String, Object> contend(McpToolGateway gateway, int threads, int repeat) throws Exception {
        int perThread = 200 / threads;
        Path dump = Files.createTempFile(dir, "monitor", ".jfr");
        long[] elapsed = new long[threads];
        Throwable[] failure = new Throwable[1];
        long wallNanos;
        try (Recording recording = new Recording()) {
            recording.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofNanos(0)).withoutStackTrace();
            recording.start();
            CountDownLatch start = new CountDownLatch(1);
            List<Thread> workers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int index = t;
                workers.add(Thread.ofPlatform().start(() -> {
                    try {
                        start.await();
                        long t0 = System.nanoTime();
                        for (int i = 0; i < perThread; i++) {
                            ServingVerificationHarness.call(gateway, "search_artifacts", "{\"query\":\"C7\"}");
                        }
                        elapsed[index] = System.nanoTime() - t0;
                    } catch (Throwable ex) {
                        failure[0] = ex;
                    }
                }));
            }
            long t0 = System.nanoTime();
            start.countDown();
            for (Thread worker : workers) {
                worker.join();
            }
            wallNanos = System.nanoTime() - t0;
            recording.stop();
            recording.dump(dump);
        }
        assertThat(failure[0]).as("contention worker failed").isNull();
        Map<String, long[]> monitors = new TreeMap<>();
        try {
            for (RecordedEvent event : RecordingFile.readAllEvents(dump)) {
                if (!event.getEventType().getName().equals("jdk.JavaMonitorEnter")) {
                    continue;
                }
                RecordedClass type = event.getValue("monitorClass");
                long[] v = monitors.computeIfAbsent(type == null ? "<none>" : type.getName(), k -> new long[2]);
                v[0]++;
                v[1] += event.getDuration().toNanos();
            }
        } finally {
            Files.deleteIfExists(dump);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("threads", threads);
        r.put("repeat", repeat);
        r.put("calls", perThread * threads);
        r.put("wallMillis", wallNanos / 1_000_000);
        r.put("throughputPerSecond", round(perThread * threads / (wallNanos / 1e9)));
        r.put("threadElapsedMillisSum", Arrays.stream(elapsed).sum() / 1_000_000);
        Map<String, Map<String, Long>> byClass = new TreeMap<>();
        monitors.forEach((k, v) -> byClass.put(k, Map.of("enters", v[0], "blockedMillis", v[1] / 1_000_000)));
        r.put("monitors", byClass);
        return r;
    }

    /** Copies each existing module's src/main/java into {@code root}; returns the skipped (absent) modules. */
    static List<String> copyModules(Path reactor, Path root, List<String> modules) throws Exception {
        List<String> skipped = new ArrayList<>();
        for (String module : modules) {
            Path from = reactor.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(from)) {
                skipped.add(module);
                continue;
            }
            Path to = root.resolve(module).resolve("src/main/java");
            long copied = 0;
            try (Stream<Path> walk = Files.walk(from)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    Path target = to.resolve(from.relativize(file).toString());
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target);
                    copied += file.toString().endsWith(".java") ? 1 : 0;
                }
            }
            assertThat(copied).as(module + " java files copied").isPositive();
        }
        Files.writeString(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId>"
                + "<artifactId>repo</artifactId><version>1</version></project>");
        return skipped;
    }

    static Map<String, Object> stats(long[] values) {
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("median", sorted[sorted.length / 2]);
        s.put("p95", sorted[(int) (sorted.length * 0.95)]);
        s.put("min", sorted[0]);
        s.put("max", sorted[sorted.length - 1]);
        return s;
    }

    private static double median(List<Double> values) {
        List<Double> sorted = values.stream().sorted().toList();
        return sorted.get(sorted.size() / 2);
    }

    static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }
}
