package io.effective.retrieval.core.api.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 508 (gap G3, FR-003): what the opt-in BM25 tail did on one search. Decided once by the Lucene lane
 * over the full candidate list, before any removal filter or page cut (FR-004), and carried beside the rows
 * and query bounds. A {@code null} outcome means the lane was not reached (control off, blank query, no
 * index, the legacy table-id path) and no {@code bm25_tail.*} code is emitted.
 *
 * @param reason        {@code null} when applied; otherwise one of
 *                      {@link SearchDiagnosticCodes#BM25_TAIL_NOT_APPLIED_REASONS}
 * @param appendedCount the BM25-phase entries the tail added to the deduplicated, eligible candidate list
 *                      (before member collapse); at least 1 when applied, 0 otherwise
 */
public record Bm25TailOutcome(String reason, int appendedCount) {

    public Bm25TailOutcome {
        if (reason == null ? appendedCount < 1 : appendedCount != 0) {
            throw new IllegalArgumentException("applied needs appendedCount >= 1; not applied needs 0");
        }
        if (reason != null && !SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED_REASONS.contains(reason)) {
            throw new IllegalArgumentException("unknown bm25Tail reason: " + reason);
        }
    }

    public static Bm25TailOutcome applied(int appendedCount) {
        return new Bm25TailOutcome(null, appendedCount);
    }

    public static Bm25TailOutcome notApplied(String reason) {
        return new Bm25TailOutcome(reason, 0);
    }

    public boolean applied() {
        return reason == null;
    }

    public String diagnosticCode() {
        return applied() ? SearchDiagnosticCodes.BM25_TAIL_APPLIED : SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED;
    }

    /** The hint payload: the shared query reference, then the outcome's own field (506's shape). */
    public Map<String, Object> hintPayload(Map<String, Object> queryRef) {
        Map<String, Object> data = new LinkedHashMap<>(queryRef == null ? Map.of() : queryRef);
        if (applied()) {
            data.put("appendedCount", appendedCount);
        } else {
            data.put("reason", reason);
        }
        return data;
    }

    public String message() {
        return applied()
                ? "bm25Tail appended " + appendedCount + " full-text row(s) below the multi-token probe rows."
                : "bm25Tail added no row: " + reason + ".";
    }

    /** The cursor carries the control only when the tail added a row (spec FR-005). */
    public RetrievalControls cursorControls(RetrievalControls controls) {
        return controls.withBm25Tail(applied());
    }
}
