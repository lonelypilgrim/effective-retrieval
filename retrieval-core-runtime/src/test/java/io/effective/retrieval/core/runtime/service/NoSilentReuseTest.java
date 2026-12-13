package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T029, FR-006/SC-003): after a force recovery over a stale-fact-cache scenario where the
 * incompatibility is ONLY in the Lucene-major/minor dimension the cache header does NOT track, NO pre-rebuild
 * id is served — re-extraction was NOT skipped. This is the end-to-end counterpart to T027a's unit-level
 * {@code decide(force=true)} assertion: a fact cache exists and is header-valid, yet the forced recovery
 * rebuilds from source and produces a NEW generation.
 */
class NoSilentReuseTest {
    @TempDir
    Path projectRoot;

    @Test
    void forceRecoveryWithValidFactCacheStillProducesNewGenerationFromSource() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);

        // The first index wrote a fact cache (header valid on CACHE_SCHEMA_VERSION + indexSchemaVersion).
        Path cachePath = FileFactCache.cachePath(IndexingCoordinator.workspacePath(root));
        assertThat(Files.exists(cachePath)).as("the staged index wrote a fact cache").isTrue();

        String preGeneration = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(root)).orElseThrow().generationId();

        // Incompatibility ONLY in the Lucene major/minor dimension the cache header does NOT track.
        IncompatibleIndexTestSupport.setManifestFingerprint(root, "1", "10.1", "effective-retrieval/1");
        RetrievalService detector = IncompatibleIndexTestSupport.freshService(root);
        assertThat(detector.loadStoredIndex(root).freshness()).isEqualTo("INCOMPATIBLE");

        // Force recovery. If the forced rebuild had taken INCREMENTAL/NOOP (because the cache header is
        // valid), the generation would be unchanged and stale facts reused. The threaded force flag forces a
        // full rebuild → a NEW generation, fingerprint reset to current, and a loadable FRESH index.
        RetrievalService recoverer = RetrievalRuntimeFactory
                .withPlugins(List.of(IncompatibleIndexTestSupport.fixturePlugin())).create(root);
        var recovered = recoverer.indexProjectForced(root);

        assertThat(recovered.freshness()).isEqualTo("FRESH");
        assertThat(recovered.artifactGenerationId())
                .as("a forced recovery over a valid-header cache must NOT reuse the prior generation")
                .isNotEqualTo(preGeneration);

        var manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        assertThat(manifest.generationId()).isEqualTo(recovered.artifactGenerationId());
        assertThat(manifest.generationId()).isNotEqualTo(preGeneration);
        // The served index reloads cleanly FRESH (no pre-rebuild stale Lucene fingerprint left over).
        assertThat(IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root).freshness())
                .isEqualTo("FRESH");
    }
}
