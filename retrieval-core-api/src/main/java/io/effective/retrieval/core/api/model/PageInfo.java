package io.effective.retrieval.core.api.model;

/**
 * Feature 083 — the canonical bounded-collection envelope fragment embedded by every shaped v1 tool
 * ({@code search_artifacts}, {@code impact}, {@code get_test_coverage}, {@code search_source}).
 *
 * <p>It carries the consistent paging vocabulary an agent needs: how many matched ({@code total}),
 * how many came back ({@code returned}), whether more exist ({@code hasMore}), how many are not in
 * this page ({@code omittedCount}), a resumable opaque {@code cursor} (nullable — the follow-up-handle
 * tools page without one), and a deterministic STRUCTURAL {@code byteEstimate} + {@code tokenEstimate}
 * for context budgeting.
 *
 * <p><b>Invariants (numeric only).</b> The record validates only the numeric structural invariants
 * {@code 0 ≤ returned ≤ total}, {@code 0 ≤ omittedCount ≤ total}, and all counts/estimates ≥ 0.
 * It deliberately does NOT hard-code {@code omittedCount == total − returned}: the shaping service
 * supplies the tool-class value (offset-cursor tools that permanently skip a single oversized item
 * use {@code total − nextOffset}; count-/byte-cap tools use {@code total − returned}). It also does
 * NOT enforce {@code hasMore ⇒ cursor != null}: follow-up-paginated tools legitimately report
 * {@code hasMore=true} with a null cursor. Those tool-class rules are enforced by the shaping service.
 *
 * @param total         number of matching items in the full result set (≥ 0)
 * @param returned      number of items in THIS page (0 ≤ returned ≤ total)
 * @param hasMore       whether items beyond this page are reachable
 * @param omittedCount  cursor-/follow-up-reachable remainder, tool-class-specific (0 ≤ omittedCount ≤ total)
 * @param cursor        opaque resumable cursor, or {@code null} (blank-normalized to {@code null})
 * @param byteEstimate  deterministic STRUCTURAL byte estimate (NOT the wire byte length), ≥ 0
 * @param tokenEstimate {@code ceil(byteEstimate / 4)}, ≥ 0
 * @since 083
 */
public record PageInfo(
        int total,
        int returned,
        boolean hasMore,
        int omittedCount,
        String cursor,
        int byteEstimate,
        int tokenEstimate
) {
    public PageInfo {
        if (total < 0) {
            throw new IllegalArgumentException("total must be non-negative");
        }
        if (returned < 0 || returned > total) {
            throw new IllegalArgumentException("returned must be between 0 and total");
        }
        if (omittedCount < 0 || omittedCount > total) {
            throw new IllegalArgumentException("omittedCount must be between 0 and total");
        }
        if (byteEstimate < 0) {
            throw new IllegalArgumentException("byteEstimate must be non-negative");
        }
        if (tokenEstimate < 0) {
            throw new IllegalArgumentException("tokenEstimate must be non-negative");
        }
        cursor = cursor == null || cursor.isBlank() ? null : cursor.trim();
    }
}
