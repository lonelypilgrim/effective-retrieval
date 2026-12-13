package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T032, FR-011/C2): a compatible Lucene index over an UNPARSEABLE graph snapshot → the whole
 * index is INCOMPATIBLE (no half-loaded serve), surfaced via the post-open fallback as {@code category=corrupt}
 * / {@code source=lucene-open-fallback}. In v1 there is NO distinct {@code snapshot-format} category — the
 * test MUST assert {@code corrupt}, not {@code snapshot-format}.
 */
class SnapshotRejectionIncompatibleTest {
    @TempDir
    Path projectRoot;

    @Test
    void unparseableGraphSnapshotWithCompatibleManifestRoutesThroughCorruptFallback() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        // Keep the manifest fingerprint CURRENT (so the pre-open gate passes), but corrupt the graph snapshot
        // body while keeping the leading '{' so verifyGraphSnapshotReadable passes and the heavier
        // graphSnapshotStore.load throws — exercising the post-open fallback (the v1 snapshot-rejection path).
        Path snapshot = IndexingCoordinator.graphSnapshotPath(root);
        Files.writeString(snapshot, "{ this is not a valid graph snapshot body");

        RetrievalService service = IncompatibleIndexTestSupport.freshService(root);

        RetrievalStatus[] holder = new RetrievalStatus[1];
        assertThatCode(() -> holder[0] = service.loadStoredIndex(root)).doesNotThrowAnyException();
        RetrievalStatus status = holder[0];

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().get(0);
        assertThat(d.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        // v1: snapshot rejection routes through corrupt (NOT snapshot-format).
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_LUCENE_OPEN_FALLBACK);
        assertThat(d.details().get(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY))
                .isNotEqualTo("snapshot-format");
    }

    /**
     * Feature 439 (FR-006): a snapshot whose artifact the record constructor rejects (here a null evidence
     * list) takes the same INCOMPATIBLE corrupt fallback with the same code and details as any other
     * corrupt body — and the human message now names the typed load failure, not a raw NPE.
     *
     * <p>The workspace is a LEGACY (pre-403, receipt-less) one: with a publication receipt present, an
     * in-place edit whose header still parses fails the receipt's graph-extent fence first and reports the
     * generation STALE (unpublished) before any load runs, so the load contract is reached only when no
     * receipt fences it — exactly the case this pins.
     */
    @Test
    void aRecordRejectionInTheSnapshotRoutesThroughTheSameFallbackNamingTheTypedFailure() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        Path snapshot = IndexingCoordinator.graphSnapshotPath(root);
        byte[] stored = Files.readAllBytes(snapshot);
        boolean gzip = stored.length > 1 && (stored[0] & 0xFF) == 0x1f && (stored[1] & 0xFF) == 0x8b;
        byte[] json = gzip ? new GZIPInputStream(new ByteArrayInputStream(stored)).readAllBytes() : stored;
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode body = (ObjectNode) mapper.readTree(json);
        assertThat(body.get("artifacts")).as("the staged fixture has an artifact to corrupt").isNotEmpty();
        ((ObjectNode) body.get("artifacts").get(0)).putNull("evidence");
        byte[] edited = mapper.writeValueAsBytes(body);
        if (gzip) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream zip = new GZIPOutputStream(out)) {
                zip.write(edited);
            }
            edited = out.toByteArray();
        }
        Files.write(snapshot, edited);
        Files.delete(IndexingCoordinator.workspacePath(root).resolve("index-publication.json"));
        assertThat(io.effective.retrieval.core.runtime.index.GenerationPublication.hasReceipt(root)).isFalse();

        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().get(0);
        assertThat(d.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_LUCENE_OPEN_FALLBACK);
        assertThat(d.message()).isEqualTo("Stored index cannot be loaded: GraphSnapshotLoadException.");
    }
}
