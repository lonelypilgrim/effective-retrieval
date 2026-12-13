package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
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
 * Feature 162 (T014/FR-010): the "only-unsafe-active" fallback. When NO active plugin declares
 * PER_FILE_SAFE there is nothing to skip on the incremental path, so {@code decide} MUST fall back with
 * the named {@code no_skip_benefit} reason rather than pay the reload machinery for zero gain — even on a
 * single-file MODIFY. The fallback rebuild stays oracle-equal to a from-scratch full rebuild.
 */
class OnlyUnsafeFallbackTest {

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String fallbackReason(IndexingManifest manifest) {
        Optional<Diagnostic> fallback = manifest.diagnostics().stream()
                .filter(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK))
                .findFirst();
        assertThat(fallback).as("a fallback diagnostic must be present").isPresent();
        return String.valueOf(fallback.get().details().get("reason"));
    }

    @Test
    void onlyUnsafeProducerActiveFallsBackWithNoSkipBenefit(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        // ONLY the aggregating (non-per-file-safe) plugin is active.
        write(proj, "first.agg", "x\ny\n");
        write(proj, "second.agg", "z\n");
        List<RetrievalPlugin> onlyUnsafe = List.of(new AggregatingFixturePlugin());
        IncrementalOracleHarness.index(proj, onlyUnsafe); // run 1: full + cache

        // A single-file MODIFY — but with no safe plugin there is nothing to skip → no_skip_benefit.
        write(proj, "second.agg", "z\nz2\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, onlyUnsafe);
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(fallbackReason(reindex)).isEqualTo("no_skip_benefit");

        // The fallback rebuild is oracle-equal to a fresh from-scratch full rebuild.
        IncrementalOracleHarness.IndexCapture afterFallback = IncrementalOracleHarness.capture(proj);
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(proj, projB);
        IncrementalOracleHarness.index(projB, List.of(new AggregatingFixturePlugin()));
        IncrementalOracleHarness.IndexCapture freshFull = IncrementalOracleHarness.capture(projB);
        assertThat(afterFallback.artifactsById()).isEqualTo(freshFull.artifactsById());
        assertThat(afterFallback.linksByKey()).isEqualTo(freshFull.linksByKey());
    }
}
