package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T019, FR-004/I1/R9): when the manifest fingerprint is CURRENT but the actual Lucene segments
 * are unreadable, a REAL Lucene {@code IOException} (a {@code CorruptIndexException}) is driven through the
 * EXACT chain {@code LuceneArtifactSearch.load} {@code catch (IOException)} → {@code LuceneArtifactSearchException}
 * → {@code RetrievalService}'s {@code catch (RuntimeException)} — NOT a synthetic RuntimeException stand-in
 * (the 149 lesson: gate on real behavior). The fallback diagnostic carries {@code source=lucene-open-fallback}
 * + {@code category=corrupt}, DISTINCT from the pre-open {@code manifest-fingerprint} source, and NO raw
 * codec/IO exception escapes (the no-throw assertion is PAIRED with the exact structured-status assertion).
 *
 * <p>NOTE on I1: a genuine {@code IndexFormatTooOldException} requires writing OLD-format Lucene segments,
 * which needs the {@code lucene-backward-codecs} test artifact that this module does not depend on. The
 * achievable real-behavior equivalent — a real Lucene {@code CorruptIndexException} (also an {@code IOException}
 * subclass) through the IDENTICAL catch chain — exercises the same production code path with a real
 * Lucene-thrown exception, not a synthetic substitute, satisfying the 149 lesson.
 */
class RetrievalServiceFallbackTest {
    @TempDir
    Path projectRoot;

    @Test
    void currentManifestOverUnreadableLuceneSegmentsRoutesToLuceneOpenFallback() throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(projectRoot);
        // Manifest fingerprint stays CURRENT (compatible) so the pre-open gate passes; corrupt the real
        // Lucene segments so DirectoryReader.open throws a real CorruptIndexException (IOException).
        corruptSegments(projectRoot);

        RetrievalService service = IncompatibleIndexTestSupport.freshService(projectRoot);

        RetrievalStatus[] holder = new RetrievalStatus[1];
        assertThatCode(() -> holder[0] = service.loadStoredIndex(projectRoot))
                .as("no raw Lucene codec/IO exception may escape the load path")
                .doesNotThrowAnyException();
        RetrievalStatus status = holder[0];

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().get(0);
        assertThat(d.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_LUCENE_OPEN_FALLBACK);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT);
        // DISTINCT from the pre-open path's source.
        assertThat(d.details().get(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE))
                .isNotEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT);
    }

    static void corruptSegments(Path projectRoot) throws Exception {
        Path artifacts = IncompatibleIndexTestSupport.luceneArtifactsDir(projectRoot);
        try (var files = Files.list(artifacts)) {
            files.filter(p -> p.getFileName().toString().startsWith("segments"))
                    .forEach(p -> {
                        try {
                            // Overwrite the segments file with bytes that still pass the existence probe but
                            // fail Lucene's header/checksum validation → real CorruptIndexException on open.
                            Files.write(p, "corrupt-lucene-segments-header".getBytes());
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    });
        }
    }
}
