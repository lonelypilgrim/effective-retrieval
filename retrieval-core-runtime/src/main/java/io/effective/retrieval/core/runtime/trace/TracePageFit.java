package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.ToIntFunction;

/**
 * Feature 524 (FR-004..FR-006; plan D2) — chooses a trace page's row count against the caller's
 * {@code maxResponseSize}. The caller measures each candidate page exactly as it will serve it (the MCP tools pass the
 * UTF-8 length of the page's JSON text). The largest row count up to {@code maxResults} whose page fits is served.
 * When even one row does not fit, that one row is served with a {@code <prefix>.page_budget_exceeded} WARN, so paging
 * always progresses. With no size function (the CLI) the page is exactly the one built before 524.
 */
final class TracePageFit {

    static final String WARN_SUFFIX = ".page_budget_exceeded";
    static final String WARN_MESSAGE =
            "One row and the reply envelope exceed maxResponseSize; this page carries only that row.";

    private TracePageFit() {
    }

    /**
     * @param pageOfSize    builds the page of at most {@code rows} rows from the request's cursor, appending the
     *                      given extra diagnostics after its own; each call must build from scratch
     * @param servedBytes   the served size of a built page, or {@code null} to page by row count alone
     * @param budget        the caller's {@code maxResponseSize}
     * @param maxResults    the row cap per page
     * @param rowsRemaining rows from the cursor position to the end of the last section
     * @param offset        rows before the cursor position (the WARN's {@code details.offset})
     */
    static <R> R fit(BiFunction<Integer, List<Diagnostic>, R> pageOfSize, ToIntFunction<? super R> servedBytes,
                     int budget, int maxResults, int rowsRemaining, int offset, String codePrefix,
                     String generationId) {
        if (servedBytes == null || rowsRemaining <= 0) {
            return pageOfSize.apply(maxResults, List.of());
        }
        // Linear descent: at most maxResults measurements, and no assumption that size grows with the row count
        // (a page that ends the trace drops its continuation, so it can be smaller than one row fewer).
        for (int rows = Math.min(maxResults, rowsRemaining); rows >= 1; rows--) {
            R page = pageOfSize.apply(rows, List.of());
            if (servedBytes.applyAsInt(page) <= budget) {
                return page;
            }
        }
        Map<String, Object> details = Map.of("maxResponseSize", budget, "offset", offset);
        Diagnostic warn = TraceDiagnostics.of(codePrefix + WARN_SUFFIX, DiagnosticSeverity.WARN, WARN_MESSAGE,
                generationId, List.of(), details);
        return pageOfSize.apply(1, List.of(warn));
    }
}
