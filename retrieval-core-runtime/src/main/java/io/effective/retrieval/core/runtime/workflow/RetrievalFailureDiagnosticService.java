package io.effective.retrieval.core.runtime.workflow;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import java.util.List;

public class RetrievalFailureDiagnosticService {
    private final RecoveryHintBuilder hints;

    public RetrievalFailureDiagnosticService() {
        this(new RecoveryHintBuilder());
    }

    public RetrievalFailureDiagnosticService(RecoveryHintBuilder hints) {
        this.hints = hints == null ? new RecoveryHintBuilder() : hints;
    }

    public WorkflowDiagnostic wrongSurfaceNoResult(String currentSurface, List<String> candidateSurfaces) {
        String target = candidateSurfaces == null || candidateSurfaces.isEmpty()
                ? ""
                : candidateSurfaces.getFirst();
        return new WorkflowDiagnostic("retrieval.wrong_surface_suspected", "WARNING",
                "No result was found on the current surface, but another local declared surface may contain evidence.",
                currentSurface == null ? "" : currentSurface, List.of(), List.of(),
                target.isBlank() ? List.of() : List.of(hints.trySurface(target, 0.92)),
                "workflow-generation-local", "core.workflow");
    }

    public WorkflowDiagnostic bm25FalsePositiveRisk(List<RankedResult> results) {
        // Feature 144: the affected list and message describe the BM25 SUBSET only — a mixed set may also
        // carry deterministic CONTENT/exact rows that are NOT at risk and must not be mislabeled.
        List<String> artifacts = (results == null ? List.<RankedResult>of() : results).stream()
                .filter(result -> result.matchPhase() == MatchPhase.BM25)
                .map(RankedResult::artifactId)
                .toList();
        return new WorkflowDiagnostic("retrieval.bm25_false_positive_risk", "WARNING",
                "Some results are BM25 lexical matches and may be false positives; prefer the "
                        + "deterministic (exact/probe/content) results or narrow further.",
                "", artifacts, List.of(), List.of(hints.narrowToExactOrProbe()),
                "workflow-generation-local", "core.workflow");
    }

    /**
     * Feature 133: the result set was ENTIRELY BM25-only with no genuine query-token support, so the
     * rows were withheld (negative-control suppression) rather than returned as confident false
     * positives. Distinct from {@code retrieval.no_results} (nothing matched at all) — here matches
     * existed but were judged untrustworthy; the hint names the explicit opt-in to retrieve them.
     */
    public WorkflowDiagnostic bm25Suppressed() {
        return new WorkflowDiagnostic("retrieval.bm25_suppressed", "WARNING",
                "BM25-only matches lacked genuine query-token support and were withheld to avoid "
                        + "confident false positives; opt into fuzzy fallback to retrieve them.",
                "", List.of(), List.of(), List.of(hints.enableFuzzyFallback()),
                "workflow-generation-local", "core.workflow");
    }

    /**
     * Feature 295 (FR-008): the recall floor re-banded otherwise-dropped BM25 rows to HEURISTIC on the
     * main search path. INFO severity — returned rows are lowest-confidence lexical hits.
     */
    public WorkflowDiagnostic bm25RecallFloorApplied(String query, int keptCount) {
        String normalizedQuery = query == null ? "" : query.trim();
        return new WorkflowDiagnostic("bm25.recall_floor_applied", "INFO",
                "Lexical BM25 matches were floored to HEURISTIC confidence (kept " + keptCount
                        + ") instead of being withheld as an empty result.",
                normalizedQuery, List.of(), List.of(), List.of(),
                "workflow-generation-local", "core.workflow");
    }

    public WorkflowDiagnostic broadQuery() {
        return new WorkflowDiagnostic("retrieval.broad_query", "WARNING",
                "The query is broad enough to hit the response bound; add artifact kind, module, path, or workflow filters.",
                "", List.of(), List.of(),
                List.of(hints.adjustBounds("Add narrower filters before increasing result limits.")),
                "workflow-generation-local", "core.workflow");
    }

    public WorkflowDiagnostic overConstrained() {
        return new WorkflowDiagnostic("retrieval.over_constrained", "WARNING",
                "No results matched the requested query and filters; relax one hard filter or inspect the declared workflow surface.",
                "", List.of(), List.of(),
                List.of(hints.adjustBounds("Relax artifact kind, module, path, or score bounds one at a time.")),
                "workflow-generation-local", "core.workflow");
    }

    /**
     * Feature 226 (T006, D-REV4): a satisfiable {@code pathFilter} removed every text/kind/module
     * match AND the path-stripped probe recovered a post-suppression result — so the path SCOPE, not
     * the corpus, is empty. QUALITATIVE: carries no count (the probe is bounded by the BM25 candidate
     * cap and mirrors suppression, so an exact dropped total would be dishonest). The supplied valid
     * globs are echoed SORTED (natural String order) so insertion-order differences cannot change the
     * bytes (FR-010/FR-013). Modeled on {@link #overConstrained()} (WARNING, relax-path recovery).
     */
    public WorkflowDiagnostic pathExcludedAll(List<String> appliedGlobs) {
        List<String> sortedGlobs = (appliedGlobs == null ? List.<String>of() : appliedGlobs).stream()
                .filter(glob -> glob != null && !glob.isBlank())
                .sorted()
                .toList();
        String scope = sortedGlobs.isEmpty() ? "" : " (applied pathFilter glob(s): " + sortedGlobs + ")";
        return new WorkflowDiagnostic("filter.path_excluded_all", "WARNING",
                "Matches existed but the pathFilter scope excluded all of them" + scope
                        + "; remove or widen pathFilter to recover them.",
                "", List.of(), List.of(),
                List.of(hints.adjustBounds("Remove or widen the pathFilter path scope to recover the excluded matches.")),
                "workflow-generation-local", "core.workflow");
    }

    /**
     * Feature 257 (T003, FR-002/FR-004): an empty/blank {@code query} produced an empty result. An empty
     * query is text-driven and enumerates nothing — distinct from {@code retrieval.no_results} (corpus
     * genuinely empty) and {@code retrieval.over_constrained} (filters too tight): here the ROOT CAUSE is
     * the empty query, not the corpus or a filter. INFO severity (advisory navigation; the request and
     * corpus are both valid). The message names {@code get_architecture} as the kind-enumeration path
     * (FR-004 (a)+(b)); modeled on {@link #overConstrained()} (factory style, single authored message).
     *
     * <p>NOTE: callers consume only {@link WorkflowDiagnostic#code()} and {@link WorkflowDiagnostic#message()};
     * the embedded {@code recoveryHints} entry below is NOT the on-wire {@code RefinementHint} — that one is
     * assembled in {@code RetrievalService.searchArtifactsForAgent} (attach point B) with
     * {@code suggestedPatch={"tool":"get_architecture"}} and this {@code .message()} as its expectedEffect.
     */
    public WorkflowDiagnostic emptyQueryNoEnumeration() {
        return new WorkflowDiagnostic("search.empty_query_no_enumeration", "INFO",
                "An empty or blank query does not enumerate a kind or the corpus; "
                        + "use get_architecture to list artifacts by kind.",
                "", List.of(), List.of(),
                List.of(hints.adjustBounds("Use get_architecture to list artifacts by kind, "
                        + "then search a specific term within that kind.")),
                "workflow-generation-local", "core.workflow");
    }

    /**
     * Feature 392 (ROADMAP #294): the query exceeded the caller-query ceiling and was refused unexecuted.
     * Request-side root cause at INFO, the same class as {@link #emptyQueryNoEnumeration()}: the request
     * and the corpus are both valid; the input is too long to execute. The message is the ONE authored
     * sentence the on-wire {@code RefinementHint.expectedEffect} carries (assembled in
     * {@code AgentSearchReadModel.refuseOverCeiling}), so the hint and this factory cannot drift. Both
     * integers are plain digits, no separators, so a parser and a human read the same number. The
     * recovery is stock text -- it is never derived from the refused query, which is never scanned.
     */
    public WorkflowDiagnostic queryCeilingExceeded(int ceiling, int actualCodePoints) {
        String message = "Query of " + actualCodePoints + " code points exceeds the " + ceiling
                + " code-point ceiling and was not executed; resend the report's title and the identifiers "
                + "it names (class, method and file names). Queries between "
                + io.effective.retrieval.core.api.model.QueryGuardBounds.THRESHOLD + " and " + ceiling
                + " code points are reduced automatically.";
        return new WorkflowDiagnostic("search.query_ceiling_exceeded", "INFO", message,
                "", List.of(), List.of(),
                List.of(hints.adjustBounds("Resend the report's title and the identifiers it names; "
                        + "keep the query at or below " + ceiling + " code points.")),
                "workflow-generation-local", "core.workflow");
    }

    public WorkflowDiagnostic staleGeneration(String freshnessState) {
        return new WorkflowDiagnostic("retrieval.stale_generation", "WARNING",
                "Retrieval generation is not current: " + freshnessState + ".",
                "", List.of(), List.of(), List.of(hints.refreshIndex()),
                "workflow-generation-local", "core.workflow");
    }

    public WorkflowDiagnostic missingLocalPrerequisite(String prerequisite) {
        return new WorkflowDiagnostic("retrieval.missing_local_prerequisite", "WARNING",
                "Local prerequisite is missing: " + prerequisite + ".",
                "", List.of(), List.of(), List.of(hints.inspectLocalDocs(prerequisite)),
                "workflow-generation-local", "core.workflow");
    }
}
