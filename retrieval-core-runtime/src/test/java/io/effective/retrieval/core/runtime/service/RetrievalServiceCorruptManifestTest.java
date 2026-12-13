package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T020, FR-014): a present-but-unparseable manifest JSON → {@code loadStoredIndex} returns a
 * structured INCOMPATIBLE/corrupt-metadata status, no {@code IndexingException}/unmapped exception escapes;
 * an ABSENT manifest still returns NOT_INDEXED (corrupt ≠ absent).
 */
class RetrievalServiceCorruptManifestTest {
    @TempDir
    Path projectRoot;

    @Test
    void corruptManifestYieldsIncompatibleCorruptMetadataAndNeverThrows() throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(projectRoot);
        IncompatibleIndexTestSupport.corruptManifest(projectRoot);

        RetrievalService service = IncompatibleIndexTestSupport.freshService(projectRoot);

        RetrievalStatus[] holder = new RetrievalStatus[1];
        assertThatCode(() -> holder[0] = service.loadStoredIndex(projectRoot))
                .as("a corrupt manifest must never throw an unmapped exception")
                .doesNotThrowAnyException();
        RetrievalStatus status = holder[0];

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().get(0);
        assertThat(d.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_COMPONENT,
                IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_MANIFEST);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT);
    }

    @Test
    void absentManifestWithoutAReceiptStillReturnsNotIndexed() throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(projectRoot);
        IncompatibleIndexTestSupport.deleteManifest(projectRoot);
        java.nio.file.Files.delete(io.effective.retrieval.core.runtime.index.IndexingCoordinator.workspacePath(projectRoot)
                .resolve("index-publication.json"));

        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(projectRoot)
                .loadStoredIndex(projectRoot);

        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics().get(0).code()).isEqualTo("index.not_indexed");
    }
}
