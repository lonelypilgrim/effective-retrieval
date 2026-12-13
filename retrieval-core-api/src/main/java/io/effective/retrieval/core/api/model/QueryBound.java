package io.effective.retrieval.core.api.model;

/**
 * Feature 385 (ROADMAP #278): one query-shape expansion that was bounded before the search engine
 * could refuse it, and what that cost.
 *
 * <p>Produced during query construction and reported to the caller; never persisted, never part of
 * the index. It lives in {@code core-api} because the response records that carry it do, and
 * {@code core-api} must not depend on the index module.
 *
 * <h2>Three unrepresentable states</h2>
 *
 * <p>The compact constructor rejects an unknown reason, a negative {@code retained}, and — the one
 * that matters most — {@code dropped == 0}. A zero-drop bound is not a bound that fired. Allowing one
 * would let a bounds list be non-empty on a query nothing happened to, which is precisely how the
 * byte-identity control's second half ("no bound fired on any query that succeeds today") could be
 * defeated while still passing.
 *
 * <p>{@code minimumMatchingNameLength} is required exactly when the reason is
 * {@link SearchDiagnosticCodes#QUERY_BOUND_CONTAINS_TIER_SKIPPED} and rejected otherwise. That is not
 * tidiness: it is the field that keeps the contains-tier report honest. The tier is skipped, not
 * proven empty, and this number states the condition a lost match would have had to satisfy — an
 * artifact whose name is at least this long — instead of implying there was nothing to lose.
 *
 * @param reason                    a member of {@link SearchDiagnosticCodes#QUERY_BOUND_CODES}
 * @param retained                  units kept; zero for a tier that is skipped whole
 * @param dropped                   units not built; always at least one
 * @param minimumMatchingNameLength contains tier only; the artifact-name length a lost match needed
 */
public record QueryBound(String reason, int retained, int dropped, Integer minimumMatchingNameLength) {

    public QueryBound {
        if (!SearchDiagnosticCodes.QUERY_BOUND_CODES.contains(reason)) {
            throw new IllegalArgumentException("unknown query bound reason: " + reason);
        }
        if (retained < 0) {
            throw new IllegalArgumentException("retained must not be negative: " + retained);
        }
        if (dropped < 1) {
            throw new IllegalArgumentException(
                    "a bound that dropped nothing did not fire; dropped must be >= 1 but was " + dropped);
        }
        boolean containsTier = SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED.equals(reason);
        if (containsTier == (minimumMatchingNameLength == null)) {
            throw new IllegalArgumentException(containsTier
                    ? "minimumMatchingNameLength is required for " + reason
                    : "minimumMatchingNameLength is only meaningful for "
                            + SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED
                            + ", not for " + reason);
        }
        if (minimumMatchingNameLength != null && minimumMatchingNameLength < 1) {
            throw new IllegalArgumentException(
                    "minimumMatchingNameLength must be positive: " + minimumMatchingNameLength);
        }
    }

    /** The contains tier, which is always skipped whole: both candidate clauses, never one of two. */
    public static QueryBound containsTierSkipped(int minimumMatchingNameLength) {
        return new QueryBound(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED, 0, 2,
                minimumMatchingNameLength);
    }

    /** A per-token clause cap: {@code retained} kept, {@code dropped} not built. */
    public static QueryBound capped(String reason, int retained, int dropped) {
        return new QueryBound(reason, retained, dropped, null);
    }
}
