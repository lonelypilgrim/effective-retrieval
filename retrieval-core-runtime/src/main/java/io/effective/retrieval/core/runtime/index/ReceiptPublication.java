package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSet;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;

import java.io.OutputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Attach counts only after installing the complete sidecar they describe. */
final class ReceiptPublication {
    private ReceiptPublication() {}

    static CoverageCensus unavailable(Path workspace, CoverageCensus census, List<Diagnostic> diagnostics,
            String generationId) {
        SkipReceiptSidecar.delete(workspace);
        String reason = ReceiptSummary.CARRY_FORWARD_UNAVAILABLE;
        diagnostics.add(new Diagnostic(IndexDiagnosticCodes.RECEIPTS_PRIOR_UNAVAILABLE, DiagnosticSeverity.INFO,
                "Skip receipts are unavailable for this generation: the prior generation's receipt set could not "
                        + "be carried forward.",
                List.of(), null, List.of(), "Run a full index (--force) to restore skip receipts.", generationId,
                "indexing-coordinator", Map.of("reason", reason)));
        return census.withReceipts(ReceiptSummary.unavailable(reason), Map.of());
    }

    static CoverageCensus attach(Path workspace, CoverageCensus census, List<String> activePlugins, ReceiptSet set,
            Function<OutputStream, OutputStream> sink) {
        String sha256;
        try {
            sha256 = SkipReceiptSidecar.write(workspace, set, sink);
        } catch (SkipReceiptSidecar.StorageFailure ex) {
            return census.withReceipts(ReceiptSummary.unavailable(ReceiptSummary.SIDECAR_WRITE_FAILED), Map.of());
        }
        Map<String, Integer> skipped = new LinkedHashMap<>();
        activePlugins.forEach(plugin -> skipped.put(plugin, 0));
        skipped.putAll(set.skippedFileCountByPlugin());
        return census.withReceipts(ReceiptSummary.of(set, sha256), skipped);
    }
}
