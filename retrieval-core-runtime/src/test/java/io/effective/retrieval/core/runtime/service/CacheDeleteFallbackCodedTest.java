package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T031, FR-007): the cache-discarding full-rebuild recovery (the codified equivalent of the
 * manual cache-delete-then-reindex stopgap) remains available and is surfaced CODED — a forced recovery emits
 * {@code index.incremental_fallback} with reason {@code forced_recovery} (not a crash, not the only policy).
 */
class CacheDeleteFallbackCodedTest {
    @TempDir
    Path projectRoot;

    @Test
    void forcedRecoveryEmitsCodedFallbackReasonForcedRecovery() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        // A fact cache exists from the first index.
        assertThat(Files.exists(FileFactCache.cachePath(IndexingCoordinator.workspacePath(root)))).isTrue();

        RetrievalService recoverer = RetrievalRuntimeFactory
                .withPlugins(List.of(IncompatibleIndexTestSupport.fixturePlugin())).create(root);
        var status = recoverer.indexProjectForced(root);

        assertThat(status.freshness()).isEqualTo("FRESH");
        Diagnostic fallback = status.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.INCREMENTAL_FALLBACK.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(fallback.details()).containsEntry("reason", "forced_recovery");
    }

    @Test
    void manualCacheDeleteThenReindexAlsoRecoversWithoutCrash() throws Exception {
        // The literal cache-delete fallback: delete the fact cache, then a normal re-index recovers cleanly.
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        Files.deleteIfExists(FileFactCache.cachePath(IndexingCoordinator.workspacePath(root)));

        RetrievalService reindexer = RetrievalRuntimeFactory
                .withPlugins(List.of(IncompatibleIndexTestSupport.fixturePlugin())).create(root);
        var status = reindexer.indexProject(root);

        assertThat(status.freshness()).isEqualTo("FRESH");
        // The no-cache full rebuild is coded too.
        assertThat(status.diagnostics()).anyMatch(
                d -> IndexDiagnosticCodes.INCREMENTAL_FALLBACK.equals(d.code()));
    }
}
