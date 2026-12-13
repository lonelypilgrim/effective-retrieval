package io.effective.retrieval.core.api.model;

/**
 * Feature 389 (ROADMAP #281): the page size {@code search_artifacts} (MCP) and {@code search} (CLI)
 * serve when {@code maxResults} is omitted — the ONE source the schema's declared {@code default}, the
 * MCP fallback and the CLI fallback all read, so none can drift from the others (research D1,
 * contract C1).
 *
 * <p>The value was decided by a pre-registered rule on live page-size arms over the pinned IQLoc
 * slice (spec FR-005; {@code specs/389-search-page-size-default/measurement/decision.md}): the smallest K in {20, 25, 30, 40} whose
 * single-page recall@10 loss against a 100-row page has a point estimate under 0.01 and a
 * version-clustered 95% CI excluding a loss of 0.02 or more. It is a SEARCH-SURFACE default: the
 * record default {@link RetrievalControls#defaults()} stays 20 and keeps sizing {@code impact},
 * {@code explain_related}, {@code trace_boundary_flow} and their CLI commands (contract C4).
 */
public final class SearchPageDefault {

    /** Rows per page when {@code maxResults} is omitted on the search surface. */
    public static final int ROWS = 30;

    private SearchPageDefault() {
    }
}
