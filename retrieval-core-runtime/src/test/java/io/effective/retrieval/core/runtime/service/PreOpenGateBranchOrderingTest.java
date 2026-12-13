package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T035a, O2): the new pre-open verdict gate does NOT fire when the manifest is ABSENT (→
 * NOT_INDEXED) or the Lucene/snapshot dir is missing (→ PARTIAL) — those branches return BEFORE the gate. The
 * existing NOT_INDEXED / PARTIAL verdicts are unchanged and carry NO {@code index.incompatible_index}
 * diagnostic.
 */
class PreOpenGateBranchOrderingTest {
    @TempDir
    Path projectRoot;

    @Test
    void absentManifestReturnsNotIndexedNotIncompatible() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        // No index staged at all → no manifest.
        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).noneMatch(
                d -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code()));
        assertThat(status.diagnostics().get(0).code()).isEqualTo("index.not_indexed");
    }

    @Test
    void manifestPresentButLuceneDirMissingReturnsPartialNotIncompatible() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        // Even with an INCOMPATIBLE fingerprint, a missing Lucene dir must return PARTIAL (the dir-missing
        // branch precedes the gate) — proving the gate does not displace the existing PARTIAL verdict.
        IncompatibleIndexTestSupport.setManifestFingerprint(root, "1", "10.1", "effective-retrieval/1");
        deleteRecursively(IncompatibleIndexTestSupport.luceneArtifactsDir(root));

        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        assertThat(status.freshness()).isEqualTo("PARTIAL");
        assertThat(status.diagnostics()).noneMatch(
                d -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code()));
        assertThat(status.diagnostics().get(0).code()).isEqualTo("index.partial_index");
    }

    @Test
    void manifestPresentButGraphSnapshotMissingReturnsPartialNotIncompatible() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        IncompatibleIndexTestSupport.setManifestFingerprint(root, "1", "10.1", "effective-retrieval/1");
        Files.delete(IndexingCoordinator.graphSnapshotPath(root));

        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        assertThat(status.freshness()).isEqualTo("PARTIAL");
        assertThat(status.diagnostics()).noneMatch(
                d -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code()));
    }

    private static void deleteRecursively(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            });
        }
    }
}
