package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T035, FR-001/R7): writer-ordering crash-safety. The fingerprinted manifest is written LAST, so
 * a current-fingerprint manifest can never sit over a NEWER Lucene generation in a clean build. To prove the
 * existing generation-mismatch path still catches the simulated-crash case (an OLD manifest left over a
 * re-indexed-newer Lucene dir), this test restores the old manifest over a newer index and asserts the load
 * is NOT served FRESH — even though the old manifest's fingerprint is itself current. (The existing path
 * reports STALE for a manifest-vs-Lucene generation mismatch; the new pre-open gate does not change that.)
 */
class WriterOrderingCrashSafetyTest {
    @TempDir
    Path projectRoot;

    @Test
    void currentFingerprintManifestOverMismatchedGenerationIsPartialNotFresh() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        IndexingManifestStore store = new IndexingManifestStore();
        IndexingManifest oldManifest = store.load(IndexingCoordinator.manifestPath(root)).orElseThrow();

        // Re-index so the Lucene + graph generations advance to a NEW generationId.
        Files.writeString(root.resolve("src/main/java/OrderQuery.java"), "class OrderQuery { int x; }");
        RetrievalRuntimeFactory.withPlugins(java.util.List.of(IncompatibleIndexTestSupport.fixturePlugin()))
                .create(root).indexProject(root);
        IndexingManifest newManifest = store.load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        assertThat(newManifest.generationId()).isNotEqualTo(oldManifest.generationId());

        // Simulate a crash that left the OLD manifest (its fingerprint is current — same build) over the
        // NEWER Lucene/graph generation.
        store.save(IndexingCoordinator.manifestPath(root), oldManifest);
        assertThat(store.load(IndexingCoordinator.manifestPath(root)).orElseThrow().fingerprint())
                .isEqualTo(io.effective.retrieval.core.runtime.index.CompatibilityFingerprint.current());

        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        // The pre-open gate passes (fingerprint current) but the existing generation-mismatch path catches it:
        // the manifest's stale generationId differs from the newer Lucene generation, so it is NOT served
        // FRESH. (The existing status() path reports STALE for a manifest-vs-Lucene mismatch; the crash-safety
        // guarantee is simply that a current-fingerprint manifest over a mismatched generation is never FRESH.)
        assertThat(status.freshness()).isNotEqualTo("FRESH");
        assertThat(status.freshness()).isEqualTo("STALE");
    }
}
