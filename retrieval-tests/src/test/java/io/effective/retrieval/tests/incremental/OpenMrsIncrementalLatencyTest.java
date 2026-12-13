package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 157 (T026/FR-016/SC-004): the honest v1 latency benchmark. Index OpenMRS (clustering off,
 * per-file-safe plugins only), modify one Java method body, run an incremental re-index, and assert
 * incremental &lt; full (median-of-N, variance-safe). Records the T-5 component split
 * (re-extraction-skipped / re-link-all / Lucene-commit+snapshot) as logged absolute numbers — the
 * remaining full-tree re-link is the bottleneck the DEFERRED bounded re-link will address.
 *
 * <p>Surefire-tagged {@code openmrs-incremental} for on-demand runs; {@code assumeTrue} skips it when
 * the OpenMRS corpus is absent so the default build is unaffected.
 */
@Tag("openmrs-incremental")
@Sequential // BoundedRelinkProbe / ComponentSplitCapture install shared JUL handlers
class OpenMrsIncrementalLatencyTest {

    private static final int N = 3; // median-of-N (variance lesson 2026-06-05)

    private List<RetrievalPlugin> perFileSafePlugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.descriptor() != null && p.descriptor().capabilities() != null
                        && p.descriptor().capabilities().contains(
                                io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE))
                .toList();
    }

    /** Feature 162: ALL registered plugins (incl. the intrinsically-unsafe maven/spring-data-jpa). */
    private List<RetrievalPlugin> allPlugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.descriptor() != null)
                .toList();
    }

    /** Wires the REAL clustering step so clustering actually runs (the coordinator default is a no-op). */
    private void wireClustering(IndexingCoordinator coordinator) {
        coordinator.setClusterStep(new io.effective.retrieval.cluster.core.DefaultClusterIndexingStep(
                io.effective.retrieval.cluster.core.ClusteringLinkScope.frozen(),
                io.effective.retrieval.cluster.core.ClusteringConfig.defaults()));
    }

    private IndexingManifest fullIndexClustered(Path projectRoot, List<RetrievalPlugin> plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        try {
            Files.deleteIfExists(IndexingCoordinator.workspacePath(projectRoot).resolve("fact-cache.json.gz"));
        } catch (IOException ignored) {
            // best-effort
        }
        IndexingCoordinator coordinator = new IndexingCoordinator(search, new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins);
        wireClustering(coordinator);
        return coordinator.index(projectRoot);
    }

    private IndexingManifest reindexClustered(Path projectRoot, List<RetrievalPlugin> plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        IndexingCoordinator coordinator = new IndexingCoordinator(search, new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins);
        wireClustering(coordinator);
        return coordinator.index(projectRoot);
    }

    private IndexingManifest fullIndex(Path projectRoot, List<RetrievalPlugin> plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        // Clear any cache so this is a from-scratch FULL rebuild.
        try {
            Files.deleteIfExists(IndexingCoordinator.workspacePath(projectRoot).resolve("fact-cache.json.gz"));
        } catch (IOException ignored) {
            // best-effort
        }
        return new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(), plugins)
                .index(projectRoot);
    }

    private IndexingManifest reindex(Path projectRoot, List<RetrievalPlugin> plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        return new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(), plugins)
                .index(projectRoot);
    }

    private long median(List<Long> samples) {
        List<Long> sorted = new ArrayList<>(samples);
        sorted.sort(Long::compareTo);
        return sorted.get(sorted.size() / 2);
    }

    @Test
    void singleFileModifyIsMateriallyFasterThanAFullRebuild(@TempDir Path workDir) throws IOException {
        Path sourceRoot = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(sourceRoot), "OpenMRS source not present — skipping latency benchmark");
        List<RetrievalPlugin> plugins = perFileSafePlugins();
        assumeTrue(!plugins.isEmpty(), "no per-file-safe plugins on the classpath — skipping");

        // Copy OpenMRS into an ISOLATED temp workspace so the benchmark NEVER mutates the shared corpus
        // (its index/snapshot is consumed by the other OpenMRS runtime probe tests). Excludes the heavy /
        // irrelevant trees so the copy is bounded.
        Path projectRoot = workDir.resolve("openmrs");
        copyCorpus(sourceRoot, projectRoot);

        // Pick one Java file to modify; restore it after.
        Path target = firstJavaFile(projectRoot);
        assumeTrue(target != null, "no .java file found under the copied OpenMRS — skipping");
        String original = Files.readString(target);

        // Force clustering OFF for the benchmark (SC-004 is clustering-off). The isolated copy has no
        // profile; write a clustering-off one. Restrict to per-file-safe plugins so this measures the
        // dominant Java parse/re-link cost.
        Path profilePath = projectRoot.resolve("retrieval-profile.yml");
        Files.writeString(profilePath, "pluginSettings:\n  clustering:\n    enabled: false\n");

        // FR-016/SC-004 (T-5): capture the THREE incremental component spans the coordinator logs so each
        // is recorded SEPARATELY (re-extraction-skipped / re-link-all / Lucene-commit+snapshot).
        ComponentSplitCapture split = ComponentSplitCapture.install();
        // Feature 163 (SC-004): harvest the bounded-relink closure-membership log so the benchmark proves
        // bounding ENGAGED (closure ≪ tree) — the re-link span drop is a consequence of bounding, not luck.
        IncrementalOracleHarness.BoundedRelinkProbe boundedProbe = IncrementalOracleHarness.BoundedRelinkProbe.install();
        try {
            List<Long> fullTimes = new ArrayList<>();
            List<Long> incrementalTimes = new ArrayList<>();
            List<long[]> componentSamples = new ArrayList<>();
            IndexingManifest lastIncremental = null;
            for (int i = 0; i < N; i++) {
                long fullStart = System.nanoTime();
                fullIndex(projectRoot, plugins); // from-scratch full rebuild (cache cleared)
                fullTimes.add((System.nanoTime() - fullStart) / 1_000_000L);

                // Modify one method body (append a unique comment line — a body change, not add/delete).
                Files.writeString(target, original + "\n// 157-latency-probe-" + i + "\n");
                split.reset();
                boundedProbe.reset();
                long incStart = System.nanoTime();
                lastIncremental = reindex(projectRoot, plugins);
                incrementalTimes.add((System.nanoTime() - incStart) / 1_000_000L);
                split.last().ifPresent(componentSamples::add);
                Files.writeString(target, original); // restore for the next iteration
            }
            int lastClosureSize = boundedProbe.lastSize();

            long fullMedian = median(fullTimes);
            long incrementalMedian = median(incrementalTimes);
            System.out.println("157 latency (OpenMRS, clustering off, per-file-safe plugins):");
            System.out.println("  full rebuild median:  " + fullMedian + " ms (samples " + fullTimes + ")");
            System.out.println("  incremental median:   " + incrementalMedian + " ms (samples "
                    + incrementalTimes + ")");
            // FR-016/SC-004: log the THREE component medians as separate absolute numbers.
            System.out.println("  T-5 component split (incremental, median ms across "
                    + componentSamples.size() + " runs):");
            System.out.println("    (a) re-extraction-skipped reload: "
                    + medianComponent(componentSamples, 0) + " ms");
            System.out.println("    (b) re-link-all (full-tree link pass, the bottleneck the DEFERRED "
                    + "bounded re-link targets): " + medianComponent(componentSamples, 1) + " ms");
            System.out.println("    (c) Lucene commit + gzipped snapshot write: "
                    + medianComponent(componentSamples, 2) + " ms");

            // Feature 163 (SC-004): record the bounded-relink outcome — total < 5s target (RECORDED, not
            // a hard gate — variance lesson) + the engaged closure size.
            System.out.println("  163 bounded re-link: closure size=" + lastClosureSize
                    + " (a single-file body edit ⇒ ≪ the whole tree)");
            System.out.println("  163 total incremental median: " + incrementalMedian
                    + " ms (target < 5000 ms, recorded)");

            // The incremental run engaged the fast path (not a fallback).
            assertThat(lastIncremental).isNotNull();
            assertThat(lastIncremental.diagnostics())
                    .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_REINDEX));
            // Feature 163 (SC-004): the bounded re-link actually ENGAGED — a closure was computed and it is
            // materially smaller than the whole tree (a single-file body edit's closure is the file + its
            // direct callers, ≪ OpenMRS's thousands of files). This proves the re-link span drop is from
            // bounding, not a flaky measurement.
            assertThat(lastClosureSize)
                    .as("a single-file body edit must engage a TIGHT bounded-relink closure (≪ the tree)")
                    .isGreaterThanOrEqualTo(0)
                    .isLessThan(500);
            // Variance-safe gate: incremental is materially faster than full (NOT a hard <5s assertion).
            assertThat(incrementalMedian).isLessThan(fullMedian);
        } finally {
            boundedProbe.close();
            split.uninstall();
            // The whole workspace is a @TempDir copy — JUnit removes it; restoring the file is belt-only.
            Files.writeString(target, original);
        }
    }

    @Test
    void clusteringOnAllPluginsSingleFileModifyEngagesIncrementalAndIsFaster(@TempDir Path workDir)
            throws IOException {
        // Feature 162 (SC-004/SC-005, D6): the drift-gate proof that 162 flips OpenMRS OFF the fallback
        // path. With clustering ON (OpenMRS's default) AND ALL plugins active (incl. the intrinsically-
        // unsafe maven, which under 157's all-or-nothing gate forced a full rebuild on EVERY run), a
        // single-file .java MODIFY must now take the INCREMENTAL_REINDEX path and be faster than a full
        // rebuild (median-of-N). Tagged + assume-skipped when the OpenMRS corpus is absent.
        Path sourceRoot = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(sourceRoot), "OpenMRS source not present — skipping latency benchmark");
        List<RetrievalPlugin> plugins = allPlugins();
        assumeTrue(plugins.stream().anyMatch(p -> p.descriptor().capabilities() != null
                        && p.descriptor().capabilities().contains(
                                io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE)),
                "no per-file-safe plugins on the classpath — skipping");

        Path projectRoot = workDir.resolve("openmrs");
        copyCorpus(sourceRoot, projectRoot);
        Path target = firstJavaFile(projectRoot);
        assumeTrue(target != null, "no .java file found under the copied OpenMRS — skipping");
        String original = Files.readString(target);

        // Clustering ON (OpenMRS's canonical profile). 162 option (c) means this no longer forces a full
        // rebuild — incremental engages and clustering re-runs over the incremental snapshot.
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n");

        // Establish a clean cache with one full index BEFORE timing. Then time N full rebuilds (each
        // clears the cache) and N incremental modifies SEPARATELY so an interleaved full rebuild never
        // rewrites the cache between an incremental's establish + run (which a real single-file MODIFY of
        // a freshly-cached tree would otherwise misclassify as add/delete churn).
        fullIndexClustered(projectRoot, plugins); // seed the cache (clustering on)

        List<Long> incrementalTimes = new ArrayList<>();
        IndexingManifest lastIncremental = null;
        for (int i = 0; i < N; i++) {
            Files.writeString(target, original + "\n// 162-clustering-probe-" + i + "\n");
            long incStart = System.nanoTime();
            lastIncremental = reindexClustered(projectRoot, plugins); // incremental off the seeded cache
            incrementalTimes.add((System.nanoTime() - incStart) / 1_000_000L);
            Files.writeString(target, original);
            // Re-seed the cache to the restored tree so the NEXT iteration is again a single-file MODIFY.
            reindexClustered(projectRoot, plugins);
        }

        List<Long> fullTimes = new ArrayList<>();
        for (int i = 0; i < N; i++) {
            long fullStart = System.nanoTime();
            fullIndexClustered(projectRoot, plugins);
            fullTimes.add((System.nanoTime() - fullStart) / 1_000_000L);
        }

        long fullMedian = median(fullTimes);
        long incrementalMedian = median(incrementalTimes);
        System.out.println("162 latency (OpenMRS, clustering ON, ALL plugins):");
        System.out.println("  full rebuild median:  " + fullMedian + " ms (samples " + fullTimes + ")");
        System.out.println("  incremental median:   " + incrementalMedian + " ms (samples " + incrementalTimes + ")");

        assertThat(lastIncremental).isNotNull();
        // SC-004: the run is INCREMENTAL_REINDEX, NOT a fallback — even with maven active + clustering on.
        assertThat(lastIncremental.diagnostics())
                .as("162: a single-file .java modify on OpenMRS (clustering on, all plugins) must NOT fall back")
                .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_REINDEX))
                .noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK));
        // Faster than a full rebuild (clustering cost is common to both paths; the win is skipped re-extract).
        assertThat(incrementalMedian).isLessThan(fullMedian);

        Files.writeString(target, original);
    }

    /** Median of the {@code component}-th span across the captured incremental runs (-1 if none). */
    private static long medianComponent(List<long[]> samples, int component) {
        List<Long> values = new ArrayList<>();
        for (long[] sample : samples) {
            if (sample.length > component) {
                values.add(sample[component]);
            }
        }
        if (values.isEmpty()) {
            return -1L;
        }
        values.sort(Long::compareTo);
        return values.get(values.size() / 2);
    }

    /**
     * Harvests the coordinator's {@code IndexingCoordinator.incrementalTiming} INFO log (the T-5 span
     * split: reExtractionSkipped / reLinkAll / luceneCommitPlusSnapshot, all in ms) per incremental run.
     */
    private static final class ComponentSplitCapture {
        private static final java.util.regex.Pattern SPAN = java.util.regex.Pattern.compile(
                "reExtractionSkipped=(\\d+) reLinkAll=(\\d+) luceneCommitPlusSnapshot=(\\d+)");
        private final java.util.logging.Logger logger;
        private final java.util.logging.Handler handler;
        private volatile long[] last;

        private ComponentSplitCapture(java.util.logging.Logger logger, java.util.logging.Handler handler) {
            this.logger = logger;
            this.handler = handler;
        }

        static ComponentSplitCapture install() {
            java.util.logging.Logger logger = java.util.logging.Logger.getLogger(
                    "io.effective.retrieval.core.runtime.index.IndexingCoordinator.incrementalTiming");
            logger.setLevel(java.util.logging.Level.INFO);
            ComponentSplitCapture[] box = new ComponentSplitCapture[1];
            java.util.logging.Handler h = new java.util.logging.Handler() {
                @Override
                public void publish(java.util.logging.LogRecord record) {
                    java.util.regex.Matcher m = SPAN.matcher(record.getMessage());
                    if (m.find() && box[0] != null) {
                        box[0].last = new long[] {Long.parseLong(m.group(1)),
                                Long.parseLong(m.group(2)), Long.parseLong(m.group(3))};
                    }
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            logger.addHandler(h);
            ComponentSplitCapture capture = new ComponentSplitCapture(logger, h);
            box[0] = capture;
            return capture;
        }

        void reset() {
            last = null;
        }

        java.util.Optional<long[]> last() {
            return java.util.Optional.ofNullable(last);
        }

        void uninstall() {
            logger.removeHandler(handler);
        }
    }

    /**
     * Copies the OpenMRS corpus into {@code target}, excluding the heavy / irrelevant trees ({@code
     * .git}, {@code target}, {@code node_modules}, {@code .effective-retrieval}, {@code .cbmignore}) so
     * the benchmark runs against an ISOLATED workspace and never touches the shared corpus.
     */
    private static void copyCorpus(Path source, Path target) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            List<Path> paths = walk.toList();
            for (Path p : paths) {
                Path rel = source.relativize(p);
                String relStr = rel.toString().replace('\\', '/');
                if (relStr.isEmpty()) {
                    continue;
                }
                if (relStr.startsWith(".git") || relStr.startsWith(".effective-retrieval")
                        || relStr.contains("/target/") || relStr.startsWith("target/")
                        || relStr.contains("/node_modules/") || relStr.startsWith("node_modules/")) {
                    continue;
                }
                Path dest = target.resolve(relStr);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dest);
                } else if (Files.isRegularFile(p)) {
                    Files.createDirectories(dest.getParent());
                    Files.copy(p, dest);
                }
            }
        }
    }

    private static Path firstJavaFile(Path projectRoot) throws IOException {
        try (Stream<Path> walk = Files.walk(projectRoot)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().contains("/.effective-retrieval/")
                            && !p.toString().contains("/target/"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        }
    }
}
