package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReceiptStorageRecoveryTest {
    @TempDir Path dir;

    @Test
    void anUnreferencedPriorFileIsNeverReadOrCarriedAsCurrent() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        var first = ReceiptFixtures.index(root, true);
        var old = ReceiptFixtures.summary(root);
        var workspace = IndexingCoordinator.workspacePath(root);
        var prior = SkipReceiptSidecar.path(workspace);
        var bytes = Files.readAllBytes(prior);
        ReceiptFixtures.write(root, "src/ok1.alpha", "BAD");
        var failed = ReceiptWriteFault.publish(root);
        assertThat(failed.artifactGenerationId()).isNotEqualTo(first.artifactGenerationId());
        assertThat(Files.readAllBytes(prior)).isEqualTo(bytes);
        assertThat(SkipReceiptSidecar.read(workspace, old.sidecarSha256())).isPresent();
        assertThat(ReceiptFixtures.receipts(root)).isEmpty();
        assertThat(ReceiptFixtures.summary(root)).isEqualTo(ReceiptSummary.unavailable("sidecar_write_failed"));
        var census = ReceiptFixtures.manifest(root).coverageCensus();
        assertThat(census.extractorRows()).isNotEmpty().allSatisfy(row -> assertThat(row.skippedFileCount()).isNull());
        assertThat(SkipReceiptQuery.run(root, SkipReceiptQuery.Request.lookup("src/ok1.alpha")))
                .isEqualTo(Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "sidecar_write_failed"));
        ReceiptFixtures.write(root, "src/shared.alpha", "SHARED revised");
        assertThat(ReceiptFixtures.index(root, false).diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.INCREMENTAL_REINDEX, IndexDiagnosticCodes.RECEIPTS_PRIOR_UNAVAILABLE);
        assertThat(ReceiptFixtures.summary(root).unavailableReason()).isEqualTo("carry_forward_unavailable");
        assertThat(prior).doesNotExist();
        assertThat(ReceiptFixtures.index(root, true).freshness()).isEqualTo("FRESH");
        var recovered = ReceiptFixtures.summary(root);
        assertThat(recovered.available()).isTrue();
        assertThat(recovered.rowCount()).isEqualTo(old.rowCount() + 1);
        assertThat(recovered.sidecarSha256()).isNotEqualTo(old.sidecarSha256());
        assertThat(ReceiptFixtures.receipts(root).orElseThrow().receipts())
                .anyMatch(row -> row.path().equals("src/ok1.alpha") && row.code().equals("alpha.parse_failure"));
    }

    @Test
    void aFailedFirstWriteDoesNotInvalidateTheIndexedGraph() {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        var published = ReceiptWriteFault.publish(root);
        assertThat(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(root))).doesNotExist();
        var reopened = ReceiptFixtures.factory().create(root);
        try {
            reopened.loadStoredIndex(root);
            assertThat(reopened.status().artifactGenerationId()).isEqualTo(published.artifactGenerationId());
            assertThat(reopened.status().freshness()).isEqualTo("FRESH");
            assertThat(ReceiptFixtures.summary(root)).isEqualTo(ReceiptSummary.unavailable("sidecar_write_failed"));
        } finally {
            reopened.release();
        }
    }

    @Test
    void anUnsafeTargetKeepsTheGenerationUnpublished() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        var target = SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(root));
        Files.delete(target);
        Files.createDirectory(target);
        var sentinel = Files.writeString(target.resolve("unrelated"), "keep");
        assertThat(ReceiptFixtures.index(root, true).freshness()).isEqualTo("FAILED");
        assertThat(Files.readString(sentinel)).isEqualTo("keep");
        assertThat(GenerationPublication.inspect(root).incomplete()).isTrue();
        assertThat(SkipReceiptQuery.run(root, SkipReceiptQuery.Request.listing()))
                .isEqualTo(Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "publication_unavailable"));
    }

    @Test
    void losingOptionalAttributionCannotHideAMandatoryManifestFailure() throws IOException {
        var root = ReceiptFixtures.tree(dir.resolve("project"));
        var service = ReceiptFixtures.factory().create(root);
        var manifest = IndexingCoordinator.manifestPath(root);
        var trapped = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            service.coordinator().receiptSink = output -> new java.io.FilterOutputStream(output) {
                @Override
                public void close() throws IOException {
                    super.close();
                    if (trapped.compareAndSet(false, true)) {
                        Files.createDirectory(manifest);
                        Files.writeString(manifest.resolve("keep"), "protected");
                        throw new IOException("optional write also failed");
                    }
                }
            };
            var outcome = service.indexProjectForced(root);
            assertThat(trapped).isTrue();
            assertThat(Files.readString(manifest.resolve("keep"))).isEqualTo("protected");
            assertThat(outcome.freshness()).isEqualTo("FAILED");
            assertThat(GenerationPublication.inspect(root).incomplete()).isTrue();
            assertThat(SkipReceiptQuery.run(root, SkipReceiptQuery.Request.listing()))
                    .isEqualTo(Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "publication_unavailable"));
        } finally {
            service.release();
        }
    }
}
