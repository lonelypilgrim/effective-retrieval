package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.runtime.output.CostSampler;
import io.effective.retrieval.core.runtime.output.MethodTrace;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 454 (FR-001, plan D2), opt-in with {@code -Der.measure.indexing=true}. It measures what one indexing
 * pass spends on source-file walks (NEW-06), the cache projection and write (IDX-08 / R2b), the linear artifact
 * lookup (IDX-09) and the relink scans (IDX-10), with the shipped plugin set, on synthetic-2000 and repo-6:
 * one forced full pass and three incremental shapes. Output: {@code target/indexing-pass-cost.json}.
 */
@Isolated
@EnabledIfSystemProperty(named = "er.measure.indexing", matches = "true")
class IndexingPassCostMeasurement {

    private static final String IDX = "io.effective.retrieval.core.runtime.index.";
    private static final List<String> FIXED = List.of(IndexingPassHarness.LOOKUP,
            IDX + "FileFactCache::buildRoot", IDX + "FileFactCache::writeCacheTo",
            IDX + "BoundedRelinkClosure::fallbackForChange", IDX + "BoundedRelinkClosure::unionSimpleNameCount",
            IDX + "BoundedRelinkClosure::unionPackageCount", IDX + "BoundedRelinkClosure::unionHasPackage",
            IDX + "IndexingCoordinator::index");
    private static final List<String> ALLOC_SITES = List.of("FileFactCache.buildRoot", "FileFactCache.writeCacheTo",
            "BoundedRelinkClosure.fallbackForChange", "IndexingCoordinator.extractLinks");
    private static final int WARMUP = 2;
    private static final int SAMPLES = 5;

    @TempDir
    Path dir;

    /** One measured pass: {@code prepare} runs untimed, {@code pass} is what is timed, traced and sampled. */
    private record Pass(String name, int addedTypes, MethodTrace.Action prepare, MethodTrace.Action pass) {
    }

    @Test
    void measure() throws Exception {
        Path reactor = IndexingPassHarness.reactorRoot();
        assertThat(IndexingPassHarness.pluginIds())
                .hasSize(IndexingPassHarness.distributionPluginModules(reactor).size());
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("feature", "454-indexing-pass-cost");
        report.put("head", System.getProperty("er.measure.head", "unknown"));
        report.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        report.put("cpus", Runtime.getRuntime().availableProcessors());
        List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
        report.put("jvmArgs", args);
        report.put("jacocoAgent", args.stream().anyMatch(a -> a.contains("jacoco")));
        report.put("jdkJavaOptions", System.getenv("JDK_JAVA_OPTIONS"));
        report.put("plugins", IndexingPassHarness.pluginIds());
        report.put("warmup", WARMUP);
        report.put("samples", SAMPLES);

        List<Map<String, Object>> corpora = new ArrayList<>();
        Path synthetic = dir.resolve("synthetic-2000");
        ServingVerificationHarness.corpus(synthetic, 2000);
        corpora.add(corpus("synthetic-2000", synthetic, synthetic.resolve("src/main/java/demo/p0/C7.java")));
        Path repo = dir.resolve("repo-6");
        Files.createDirectories(repo);
        report.put("repo6Skipped", SearchStoredFieldCostMeasurement.copyModules(reactor, repo,
                SearchStoredFieldCostMeasurement.REPO_6));
        corpora.add(corpus("repo-6", repo, target(repo)));
        report.put("corpora", corpora);

        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        Path out = Path.of("target/indexing-pass-cost.json");
        Files.createDirectories(out.toAbsolutePath().getParent());
        mapper.writeValue(out.toFile(), report);
        System.out.println("IDX454-MEASURE wrote " + out.toAbsolutePath());
    }

    /** The first {@code .java} file, in sorted order, whose directory holds at least five Java files. */
    private static Path target(Path root) throws Exception {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                try (Stream<Path> siblings = Files.list(file.getParent())) {
                    if (siblings.filter(p -> p.toString().endsWith(".java")).count() >= 5) {
                        return file;
                    }
                }
            }
        }
        throw new AssertionError("no populated package in " + root);
    }

    private Map<String, Object> corpus(String name, Path root, Path file) throws Exception {
        RetrievalService service = IndexingPassHarness.service(root);
        long t = System.nanoTime();
        service.indexProjectForced(root);
        long coldMillis = (System.nanoTime() - t) / 1_000_000;
        String base = Files.readString(file);
        int[] k = {0};
        MethodTrace.Action restore = () -> {
            Files.writeString(file, base);
            service.indexProject(root);
        };
        List<Pass> passes = List.of(
                new Pass("full", 0, () -> { }, () -> service.indexProjectForced(root)),
                new Pass("incremental-comment", 0,
                        () -> { restore.run(); IndexingPassHarness.comment(file, base, ++k[0]); },
                        () -> service.indexProject(root)),
                new Pass("incremental-add-1", 1,
                        () -> { restore.run(); IndexingPassHarness.addTypes(file, base, 1, ++k[0]); },
                        () -> service.indexProject(root)),
                new Pass("incremental-add-50", 50,
                        () -> { restore.run(); IndexingPassHarness.addTypes(file, base, 50, ++k[0]); },
                        () -> service.indexProject(root)));

        // Discovery (plan D2 step 2): the walk sites of a full pass and a comment-only incremental pass. The add
        // shapes are discovered too and must reveal no further site (final diff gate, Opus optional).
        Map<String, Long> discovered = new TreeMap<>();
        Map<String, Object> walksPerPass = new LinkedHashMap<>();
        for (Pass pass : passes) {
            pass.prepare().run();
            IndexingPassHarness.WalkSites w = IndexingPassHarness.walkSites(dir, pass.pass());
            assertThat(w.unattributed()).as(name + "/" + pass.name() + " unattributed walks").isZero();
            walksPerPass.put(pass.name(), Map.of("walks", w.walks(), "events", w.events(), "sites", w.sites()));
            if (pass.addedTypes() == 0) {
                w.sites().forEach((s, n) -> discovered.merge(s, n, Long::sum));
            } else {
                assertThat(discovered.keySet()).as(name + "/" + pass.name() + " reveals no new walk site")
                        .containsAll(w.sites().keySet());
            }
        }
        List<String> siteFilters = discovered.keySet().stream().filter(s -> s.contains("::")).toList();
        List<String> filters = new ArrayList<>(siteFilters);
        filters.addAll(FIXED);
        List<String> siteKeys = siteFilters.stream().map(IndexingPassCostMeasurement::key).toList();
        String clearKey = key(IndexingPassHarness.CLEAR_DIRECTORY);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("corpus", name);
        result.put("javaFiles", countJava(root));
        result.put("targetFile", root.relativize(file).toString());
        result.put("coldFullMillis", coldMillis);
        result.put("discoveredSites", discovered);
        result.put("walksPerPass", walksPerPass);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Pass pass : passes) {
            rows.add(measurePass(pass, filters, siteKeys, clearKey));
        }
        Files.writeString(file, base);
        service.indexProject(root);
        result.put("passes", rows);
        return result;
    }

    private Map<String, Object> measurePass(Pass pass, List<String> filters, List<String> siteKeys, String clearKey)
            throws Exception {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        threads.setThreadAllocatedMemoryEnabled(true);
        for (int i = 0; i < WARMUP; i++) {
            pass.prepare().run();
            pass.pass().run();
        }
        long[] wall = new long[SAMPLES];
        long[] alloc = new long[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            pass.prepare().run();
            long a0 = threads.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            pass.pass().run();
            wall[i] = (System.nanoTime() - t0) / 1_000;
            alloc[i] = threads.getCurrentThreadAllocatedBytes() - a0;
        }
        pass.prepare().run();
        MethodTrace.Result trace = MethodTrace.trace(dir, filters, 1, pass.pass());
        pass.prepare().run();
        AllocationAttribution.Sampled sampled = AllocationAttribution.sample(dir, 1,
                "IndexingPassCostMeasurement", ALLOC_SITES, pass.pass()::run);

        long indexNanos = trace.nanos("IndexingCoordinator::index");
        Map<String, Object> sites = new TreeMap<>();
        for (String site : siteKeys) {
            sites.put(site, Map.of("count", trace.count(site), "nanos", trace.nanos(site)));
        }
        long walkNanos = unionNanos(trace, siteKeys.stream().filter(s -> !s.equals(clearKey)).toList());
        long union = trace.count("BoundedRelinkClosure::unionSimpleNameCount");
        long pkg = trace.count("BoundedRelinkClosure::unionPackageCount");
        assertThat(union).as(pass.name() + " unionSimpleNameCount (shape validity)").isEqualTo(pass.addedTypes());
        assertThat(pkg).as(pass.name() + " unionPackageCount (shape validity)").isEqualTo(pass.addedTypes());
        assertThat(trace.count("BoundedRelinkClosure::fallbackForChange"))
                .as(pass.name() + " took the " + (pass.name().equals("full") ? "full" : "incremental") + " path")
                .isEqualTo(pass.name().equals("full") ? 0 : 1);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("pass", pass.name());
        row.put("addedTypes", pass.addedTypes());
        row.put("wallMicros", CostSampler.stats(wall));
        row.put("allocatedBytes", CostSampler.stats(alloc));
        row.put("indexNanos", indexNanos);
        row.put("indexCount", trace.outermost("IndexingCoordinator::index").size());
        row.put("sites", sites);
        row.put("walkNanos", walkNanos);
        row.put("walkShare", indexNanos == 0 ? 0 : (double) walkNanos / indexNanos);
        row.put("clearDirectoryNanos", trace.nanos(clearKey));
        for (String m : List.of("FileFactCache::buildRoot", "FileFactCache::writeCacheTo",
                "BoundedRelinkClosure::fallbackForChange", "BoundedRelinkClosure::unionSimpleNameCount",
                "BoundedRelinkClosure::unionPackageCount", "BoundedRelinkClosure::unionHasPackage",
                "ExtractionContext::artifactLookup")) {
            row.put(m, Map.of("count", trace.count(m), "nanos", trace.nanos(m)));
        }
        row.put("writeCacheToShare", indexNanos == 0 ? 0 : (double) trace.nanos("FileFactCache::writeCacheTo") / indexNanos);
        row.put("fallbackShare", indexNanos == 0 ? 0
                : (double) trace.nanos("BoundedRelinkClosure::fallbackForChange") / indexNanos);
        Map<String, Object> allocation = new LinkedHashMap<>();
        allocation.put("sampledTotalBytes", sampled.total());
        allocation.put("samples", sampled.samples());
        allocation.put("maxDepth", sampled.maxDepth());
        allocation.put("truncatedBytes", sampled.truncated());
        allocation.put("firstSampleDroppedBytes", sampled.firstSampleDropped());
        Map<String, Object> under = new LinkedHashMap<>();
        for (String site : ALLOC_SITES) {
            under.put(site, Map.of("bytes", sampled.containing().getOrDefault(site, 0L), "share", sampled.share(site)));
        }
        allocation.put("under", under);
        allocation.put("topFirstFrames", sampled.topFirstFrames());
        row.put("allocation", allocation);
        System.out.println("IDX454-MEASURE " + pass.name() + " wall=" + CostSampler.stats(wall).get("median")
                + "us index=" + indexNanos / 1_000_000 + "ms walkShare=" + row.get("walkShare")
                + " writeShare=" + row.get("writeCacheToShare") + " fallbackShare=" + row.get("fallbackShare")
                + " buildRootMB=" + sampled.containing().getOrDefault("FileFactCache.buildRoot", 0L) / 1_000_000);
        return row;
    }

    /** {@code SimpleClass::method} for a {@code fqcn::method} filter, the key {@link MethodTrace} reports. */
    private static String key(String filter) {
        String type = filter.substring(0, filter.indexOf("::"));
        return type.substring(type.lastIndexOf('.') + 1) + filter.substring(filter.indexOf("::"));
    }

    /** Total time covered by the outermost calls of {@code keys}, with overlapping windows merged once. */
    static long unionNanos(MethodTrace.Result trace, List<String> keys) {
        List<MethodTrace.Call> calls = new ArrayList<>();
        keys.forEach(k -> calls.addAll(trace.outermost(k)));
        calls.sort(Comparator.comparingLong(MethodTrace.Call::start));
        long total = 0;
        long end = Long.MIN_VALUE;
        for (MethodTrace.Call c : calls) {
            if (c.start() >= end) {
                total += c.end() - c.start();
                end = c.end();
            } else if (c.end() > end) {
                total += c.end() - end;
                end = c.end();
            }
        }
        return total;
    }

    private static long countJava(Path root) throws Exception {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> p.toString().endsWith(".java")).count();
        }
    }
}
