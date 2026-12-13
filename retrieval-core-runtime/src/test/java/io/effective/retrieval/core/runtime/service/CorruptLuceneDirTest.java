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
 * Feature 174 (T033, FR-004): a truncated / wrong-magic Lucene segment dir (not interrupted-swap recoverable)
 * with a COMPATIBLE manifest fingerprint → a structured {@code corrupt} status via the post-open fallback; no
 * raw codec/IO exception escapes (the no-throw assertion is PAIRED with the exact structured-status assertion).
 */
class CorruptLuceneDirTest {
    @TempDir
    Path projectRoot;

    @Test
    void corruptLuceneSegmentsYieldStructuredCorruptStatusNoThrow() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        // Manifest fingerprint stays compatible; corrupt the real Lucene segments (wrong magic bytes).
        RetrievalServiceFallbackTest.corruptSegments(root);

        RetrievalService service = IncompatibleIndexTestSupport.freshService(root);

        RetrievalStatus[] holder = new RetrievalStatus[1];
        assertThatCode(() -> holder[0] = service.loadStoredIndex(root))
                .as("no raw codec/IO exception may escape a corrupt Lucene dir")
                .doesNotThrowAnyException();
        RetrievalStatus status = holder[0];

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().get(0);
        assertThat(d.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_LUCENE_OPEN_FALLBACK);
    }
}
