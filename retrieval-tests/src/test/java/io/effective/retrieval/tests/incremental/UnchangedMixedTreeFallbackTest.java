package io.effective.retrieval.tests.incremental;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 448 (IDX-15): re-indexing an UNCHANGED tree while a per-file-safe and a cross-file producer are
 * both active still takes the conservative full rebuild (157 FR-011), and its fallback diagnostic now names
 * that case -- {@code unchanged_tree_cross_file_producer} -- instead of {@code unsupported_edit_class},
 * which sent an investigation (feature 306's mtime-only driver) looking for an edit that never happened.
 */
class UnchangedMixedTreeFallbackTest {

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void unchangedMixedTreeRebuildsWithItsOwnReason(@TempDir Path a, @TempDir Path b) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        write(proj, "a.node", "A1|Alpha1|B1\n");
        write(proj, "b.node", "B1|Bravo1|\n");
        write(proj, "x.agg", "line1\nline2\n");
        List<RetrievalPlugin> mixed = List.of(new NodeFixturePlugin(), new AggregatingFixturePlugin());
        IncrementalOracleHarness.index(proj, mixed); // run 1: full + cache

        IndexingManifest reindex = IncrementalOracleHarness.index(proj, mixed); // nothing changed

        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("still the conservative full rebuild, never a NOOP").isEqualTo(RunType.INCREMENTAL_FALLBACK);
        List<Diagnostic> fallbacks = reindex.diagnostics().stream()
                .filter(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK)).toList();
        assertThat(fallbacks).hasSize(1);
        assertThat(fallbacks.get(0).details().get("reason")).isEqualTo("unchanged_tree_cross_file_producer");
        assertThat(fallbacks.get(0).message())
                .isEqualTo("Re-index fell back to a full rebuild: unchanged_tree_cross_file_producer.");

        // The rebuild is oracle-equal to a from-scratch full index of the same tree.
        IncrementalOracleHarness.IndexCapture afterFallback = IncrementalOracleHarness.capture(proj);
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(proj, projB);
        IncrementalOracleHarness.index(projB, mixed);
        IncrementalOracleHarness.IndexCapture freshFull = IncrementalOracleHarness.capture(projB);
        assertThat(afterFallback.artifactsById()).isEqualTo(freshFull.artifactsById());
        assertThat(afterFallback.linksByKey()).isEqualTo(freshFull.linksByKey());
    }
}
