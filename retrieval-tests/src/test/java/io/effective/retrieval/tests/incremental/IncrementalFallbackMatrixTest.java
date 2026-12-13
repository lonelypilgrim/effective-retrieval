package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T023/FR-010/SC-002): the fallback matrix — each FR-010 trigger produces a CORRECT
 * full rebuild (oracle-equal) carrying the expected NAMED diagnostic reason; no trigger yields a
 * stale or partial incremental result. Reasons asserted exactly via the diagnostic details.
 */
class IncrementalFallbackMatrixTest {

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void seed(Path proj) throws IOException {
        write(proj, "a.node", "A1|Alpha1|B1\n");
        write(proj, "b.node", "B1|Bravo1|\n");
    }

    private String fallbackReason(IndexingManifest manifest) {
        Optional<Diagnostic> fallback = manifest.diagnostics().stream()
                .filter(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK))
                .findFirst();
        assertThat(fallback).as("a fallback diagnostic must be present").isPresent();
        return String.valueOf(fallback.get().details().get("reason"));
    }

    /** Asserts the run fell back with {@code expectedReason} AND equals a from-scratch full rebuild. */
    private void assertFallbackOracleEqual(Path workA, Path workB, IndexingManifest reindexManifest,
            Path projA, List<RetrievalPlugin> plugins, String expectedReason) throws IOException {
        assertThat(fallbackReason(reindexManifest)).isEqualTo(expectedReason);
        IncrementalOracleHarness.IndexCapture afterFallback = IncrementalOracleHarness.capture(projA);

        Path projB = workB.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins);
        IncrementalOracleHarness.IndexCapture freshFull = IncrementalOracleHarness.capture(projB);

        assertThat(afterFallback.artifactsById()).isEqualTo(freshFull.artifactsById());
        assertThat(afterFallback.linksByKey()).isEqualTo(freshFull.linksByKey());
    }

    @Test
    void missingCacheTriggersFullRebuild(@TempDir Path a, @TempDir Path b) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        // First index has no cache → no_cache.
        IndexingManifest first = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        assertFallbackOracleEqual(a, b, first, proj, IncrementalOracleHarness.nodePlugins(), "no_cache");
    }

    @Test
    void corruptCacheTriggersFullRebuild(@TempDir Path a, @TempDir Path b) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        // Corrupt the cache: a non-gzip blob.
        Files.write(FileFactCache.cachePath(IndexingCoordinator.workspacePath(proj)),
                new byte[] {9, 9, 9, 9});
        write(proj, "b.node", "B1|Bravo1MODIFIED|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        assertFallbackOracleEqual(a, b, reindex, proj, IncrementalOracleHarness.nodePlugins(), "unverified_generation_cache");
    }

    @Test
    void profileInputChangeTriggersFullRebuildEvenWithNoFileChange(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        // Change pluginSettings (a real input) WITHOUT changing any indexed file → profile_input_changed.
        write(proj, "retrieval-profile.yml", "pluginSettings:\n  java-source:\n    weight: 7\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        assertFallbackOracleEqual(a, b, reindex, proj, IncrementalOracleHarness.nodePlugins(),
                "profile_input_changed");
    }

    @Test
    void pluginSetChangeTriggersFullRebuild(@TempDir Path a, @TempDir Path b) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        // Index with TWO per-file-safe plugins.
        List<RetrievalPlugin> twoPlugins = List.of(new NodeFixturePlugin(), new TestsJunitNoopPlugin());
        IncrementalOracleHarness.index(proj, twoPlugins);
        // Re-index with only ONE plugin → plugin_set_changed.
        write(proj, "b.node", "B1|Bravo1MODIFIED|\n");
        List<RetrievalPlugin> onePlugin = IncrementalOracleHarness.nodePlugins();
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, onePlugin);
        assertFallbackOracleEqual(a, b, reindex, proj, onePlugin, "plugin_set_changed");
    }

    @Test
    void mixedSafeAndUnsafeProducerEngagesIncrementalWithUnsafeReextract(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // Feature 162 (FR-001): an UNSAFE producer (the aggregator, id "maven") active alongside a SAFE
        // producer (NodeFixture) NO LONGER forces a full rebuild. A single-file MODIFY of a safe-OWNED
        // file (b.node) engages INCREMENTAL: the safe plugin reloads unchanged-file artifacts from cache
        // + re-extracts only b.node, while the unsafe aggregator re-extracts ALL .agg files (so its
        // cross-file aggregate stays current) — the result is oracle-equal to a full rebuild.
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        write(proj, "x.agg", "line1\nline2\n");
        List<RetrievalPlugin> withAggregator = List.of(new NodeFixturePlugin(), new AggregatingFixturePlugin());
        IncrementalOracleHarness.index(proj, withAggregator);
        write(proj, "b.node", "B1|Bravo1MODIFIED|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, withAggregator);
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("a safe-owned single-file modify engages incremental even with an unsafe producer active")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        IncrementalOracleHarness.IndexCapture afterIncremental = IncrementalOracleHarness.capture(proj);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(proj, projB);
        IncrementalOracleHarness.index(projB, withAggregator);
        IncrementalOracleHarness.IndexCapture freshFull = IncrementalOracleHarness.capture(projB);
        assertThat(afterIncremental.artifactsById()).isEqualTo(freshFull.artifactsById());
        assertThat(afterIncremental.linksByKey()).isEqualTo(freshFull.linksByKey());
    }

    @Test
    void unsafeOwnedFileModifyFallsBackWithNamedReason(@TempDir Path a, @TempDir Path b) throws IOException {
        // Feature 162 (FR-010): modifying a file owned ONLY by the unsafe aggregator (a .agg file) →
        // unsafe_owned_file_modified fallback (the safe NodeFixture has nothing changed to skip-reload
        // for that file, and the unsafe producer's aggregate is cross-file). Oracle-equal full rebuild.
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        write(proj, "x.agg", "line1\nline2\n");
        List<RetrievalPlugin> withAggregator = List.of(new NodeFixturePlugin(), new AggregatingFixturePlugin());
        IncrementalOracleHarness.index(proj, withAggregator);
        write(proj, "x.agg", "line1\nline2\nline3\n"); // modify the unsafe-owned file
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, withAggregator);
        assertFallbackOracleEqual(a, b, reindex, proj, withAggregator, "unsafe_owned_file_modified");
    }

    @Test
    void clusteringEnabledNoLongerForcesFullRebuild(@TempDir Path a, @TempDir Path b) throws IOException {
        // Feature 162 (FR-009, option c): clustering-on NO LONGER falls back. The clustering_enabled gate
        // is removed; a single-file safe-owned modify engages the INCREMENTAL path and clustering re-runs
        // over the freshly-built incremental snapshot.
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        write(proj, "retrieval-profile.yml", "pluginSettings:\n  clustering:\n    enabled: true\n");
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        write(proj, "b.node", "B1|Bravo1MODIFIED|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);
    }

    @Test
    void addFileTriggersUnsupportedEditClassFullRebuild(@TempDir Path a, @TempDir Path b) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        write(proj, "c.node", "C1|Charlie1|\n"); // an ADD → unsupported_edit_class
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        assertFallbackOracleEqual(a, b, reindex, proj, IncrementalOracleHarness.nodePlugins(),
                "unsupported_edit_class");
    }

    @Test
    void deleteFileTriggersUnsupportedEditClassFullRebuild(@TempDir Path a, @TempDir Path b) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        write(proj, "c.node", "C1|Charlie1|\n");
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        Files.delete(proj.resolve("c.node")); // a DELETE → unsupported_edit_class
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        assertFallbackOracleEqual(a, b, reindex, proj, IncrementalOracleHarness.nodePlugins(),
                "unsupported_edit_class");
    }
}
