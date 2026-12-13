package io.effective.retrieval.core.runtime.workflow;

import io.effective.retrieval.core.api.model.IndexRemediation;
import io.effective.retrieval.core.api.workflow.RecoveryHint;
import java.util.List;
import java.util.Map;

public class RecoveryHintBuilder {
    public RecoveryHint trySurface(String surface, double confidence) {
        return new RecoveryHint(RecoveryHint.Type.TRY_SURFACE, "search_artifacts", surface,
                Map.of("artifact_kinds", List.of(surface), "max_results", 10),
                "Try the next local declared surface without executing fallback search automatically.",
                confidence, "fh_try_" + surface.replace('.', '_').replace('-', '_'));
    }

    public RecoveryHint narrowToExactOrProbe() {
        return new RecoveryHint(RecoveryHint.Type.NARROW_QUERY, "search_artifacts", "",
                Map.of("prefer_match_phases", List.of("EXACT", "PROBE"), "min_score", 0.85),
                "Prefer exact artifact IDs, names, or structured probes before trusting BM25-only text matches.",
                0.88, "fh_prefer_exact_probe");
    }

    public RecoveryHint adjustBounds(String reason) {
        return new RecoveryHint(RecoveryHint.Type.ADJUST_BOUNDS, "search_artifacts", "",
                Map.of("max_results", 10, "min_score", 0.25), reason, 0.8, "fh_adjust_bounds");
    }

    /**
     * Feature 133: names the explicit BM25/fuzzy opt-in so an agent that received an empty result set
     * after negative-control suppression knows exactly how to retrieve the low-confidence matches.
     */
    public RecoveryHint enableFuzzyFallback() {
        return new RecoveryHint(RecoveryHint.Type.ADJUST_BOUNDS, "search_artifacts", "",
                Map.of("include_fuzzy_matches", true),
                "Set includeFuzzyMatches=true (MCP) or pass --include-fuzzy (CLI) to retrieve the "
                        + "suppressed BM25-only matches as low-confidence (HEURISTIC) results.",
                0.6, "fh_enable_fuzzy_fallback");
    }

    public RecoveryHint refreshIndex() {
        return new RecoveryHint(RecoveryHint.Type.REFRESH_INDEX, "index_project", "",
                Map.of("local_only", true), "Refresh the local artifact and graph index before retrying.",
                0.95, "fh_refresh_index");
    }

    // Feature 317 note: there is deliberately NO adjustSelectionScope(ruleKind) factory here.
    // SourceSearchResult carries Diagnostic objects and no RecoveryHint list, so search_source's
    // recovery seam is Diagnostic.recommendedAction, sourced from SourceExclusionRecovery. An
    // earlier revision shipped such a factory with no production caller; the final review flagged it
    // as dead production LOC in the SC-005 denominator and it was removed rather than left to imply
    // a wiring that does not exist.

    /**
     * Feature 317 (FR-007): the recovery for an unusable index, on any query-time surface.
     *
     * <p>Renders feature 316's frozen connect-time wording verbatim via
     * {@link IndexRemediation#INDEX} rather than paraphrasing it, so an agent that saw the
     * instruction at connect and the diagnostic mid-session reads one command, not two.
     */
    public RecoveryHint indexProject() {
        return new RecoveryHint(RecoveryHint.Type.REFRESH_INDEX, "index_project", "",
                Map.of("local_only", true),
                "No usable index for this project. Run: " + IndexRemediation.INDEX,
                0.95, "fh_index_project");
    }

    /**
     * Feature 317 (FR-007): {@code resolve.no_match} WITH near-misses.
     *
     * <p>Deliberately names no single winner: the list is already totally ordered and capped, and a
     * prose winner would be a second, unpinned ranking.
     */
    public RecoveryHint retryWithNearMiss() {
        return new RecoveryHint(RecoveryHint.Type.NARROW_QUERY, "resolve_symbol", "",
                Map.of("use_near_misses", true),
                "No symbol resolved under that name. Re-issue resolve_symbol with one of the "
                        + "returned nearMisses names.",
                0.85, "fh_resolve_near_miss_retry");
    }

    /**
     * Feature 515 (FR-006): {@code resolve.no_match} WITH token near misses. The reason names the lists
     * present, so it never points at an empty one.
     */
    public RecoveryHint retryWithTokenNearMiss(boolean withNearMisses) {
        String lists = withNearMisses ? "nearMisses or tokenNearMisses" : "tokenNearMisses";
        return new RecoveryHint(RecoveryHint.Type.NARROW_QUERY, "resolve_symbol", "",
                Map.of("use_near_misses", true),
                "No symbol resolved under that name. Re-issue resolve_symbol with one of the returned "
                        + lists + " names.",
                0.85, "fh_resolve_token_near_miss_retry");
    }

    /**
     * Feature 317 (FR-007): {@code resolve.no_match} with NO near-misses.
     *
     * <p>Must not suggest re-resolving — with nothing to re-resolve to, that is a loop. Sends the
     * agent to the lexical surface instead.
     */
    public RecoveryHint searchInsteadOfResolving() {
        return new RecoveryHint(RecoveryHint.Type.TRY_SURFACE, "search_artifacts", "",
                Map.of("max_results", 10),
                "No symbol resolved under that name and no close match exists. Search for the term "
                        + "with search_artifacts instead of resolving again.",
                0.8, "fh_resolve_fallback_search");
    }

    public RecoveryHint inspectLocalDocs(String prerequisite) {
        return new RecoveryHint(RecoveryHint.Type.INSPECT_DOCS, "get_plugin_docs", "",
                Map.of("section", "workflow-playbooks", "missing", prerequisite, "local_only", true),
                "Inspect local plugin documentation and prerequisites; do not fetch remote data.",
                0.86, "fh_inspect_local_docs");
    }
}
