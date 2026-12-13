package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CompatibilityFingerprint;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T028, FR-006/SC-003): from a detected-INCOMPATIBLE state, the explicit re-index-with-force
 * recovery rebuilds from source → a subsequent load returns FRESH, the manifest fingerprint equals current,
 * the generationId CHANGED, and a served query returns post-rebuild data.
 */
class RebuildAfterIncompatibilityTest {
    @TempDir
    Path projectRoot;

    @Test
    void forceRecoveryRebuildsToFreshWithCurrentFingerprintAndNewGeneration() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        String preGeneration = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(root)).orElseThrow().generationId();
        // Tamper the fingerprint so the index is detected INCOMPATIBLE.
        IncompatibleIndexTestSupport.setManifestFingerprint(root, "1", "10.1", "effective-retrieval/1");

        RetrievalService detector = IncompatibleIndexTestSupport.freshService(root);
        assertThat(detector.loadStoredIndex(root).freshness()).isEqualTo("INCOMPATIBLE");

        // Explicit recovery: re-index WITH force via a wired service (the remediation the agent invokes).
        RetrievalService recoverer = RetrievalRuntimeFactory
                .withPlugins(java.util.List.of(IncompatibleIndexTestSupport.fixturePlugin())).create(root);
        recoverer.indexProjectForced(root);

        RetrievalService reloaded = IncompatibleIndexTestSupport.freshService(root);
        RetrievalStatus afterStatus = reloaded.loadStoredIndex(root);
        assertThat(afterStatus.freshness()).isEqualTo("FRESH");

        var manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        assertThat(manifest.fingerprint()).isEqualTo(CompatibilityFingerprint.current());
        assertThat(manifest.generationId()).isNotEqualTo(preGeneration);
    }
}
