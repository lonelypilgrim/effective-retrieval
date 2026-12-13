package io.effective.retrieval.core.runtime.explain;

/**
 * Feature 182 — the structured honest-absence record (FR-010/FR-011). {@code reason} is one of the
 * stable codes ({@code no_path_within_bounds}, {@code search_budget_exhausted}, {@code missing_endpoint},
 * {@code self_reference}, {@code not_indexed}, {@code stale_generation}), each traced to a REAL signal
 * (contracts/why-not-codes.md). {@code budgetExhausted} is non-null only for
 * {@code search_budget_exhausted}.
 */
public record WhyNot(
        String reason,
        String message,
        String from,
        String to,
        int searchedDepth,
        Boolean budgetExhausted
) {
    public static final String NO_PATH_WITHIN_BOUNDS = "no_path_within_bounds";
    public static final String SEARCH_BUDGET_EXHAUSTED = "search_budget_exhausted";
    public static final String MISSING_ENDPOINT = "missing_endpoint";
    public static final String SELF_REFERENCE = "self_reference";
    public static final String NOT_INDEXED = "not_indexed";
    public static final String STALE_GENERATION = "stale_generation";

    /**
     * Feature 337 (FR-003) — the generation's persisted histogram is structurally implausible, so an
     * empty path set cannot be reported as {@link #NO_PATH_WITHIN_BOUNDS}. That code is an assertion
     * about the GRAPH ("no path exists within these bounds"); this one is an assertion about the INDEX
     * ("this generation is not trustworthy for absence"). Emitting the former on a wiped call graph is
     * precisely the confident falsehood this feature exists to prevent, which is why the replacement is
     * a distinct code rather than a reworded message on the old one — an agent filtering on the code
     * must be able to tell the two apart.
     */
    public static final String ABSENCE_NOT_TRUSTWORTHY = "absence_not_trustworthy";
}
