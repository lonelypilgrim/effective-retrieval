package io.effective.retrieval.core.api.model;

import java.util.List;

public record AgentNavigationResponse<T>(
        String generationId,
        List<T> data,
        String summary,
        List<String> followupHandles,
        boolean truncated,
        int responseSizeBytes,
        ContinuationMetadata continuation,
        List<String> diagnostics,
        ResponseConfidence responseConfidence,
        List<RefinementHint> refinementHints,
        PageInfo pageInfo,
        /**
         * Feature 351 (FR-016): the tokenization mode of the index that SERVED this response, or
         * {@code null} for every tool that is not a lexical search.
         *
         * <p>Nullable and search-only, exactly like {@link PageInfo} above — the precedent this
         * follows. Populated on the ONE shared construction path so MCP {@code search_artifacts} and
         * the CLI {@code search} command cannot report different values, and read from the index
         * STAMP rather than the profile: a profile that disagrees with the stamp is refused at open,
         * so the stamp is the only value that was ever in effect.
         *
         * <p>Deliberately not a diagnostic. A diagnostic on every successful search is noise, and this
         * is index state, in the same family as {@code generationId}.
         */
        String tokenizationMode,
        /**
         * Feature 369 (branch D1, FR-005/FR-017): the grounding signal, or {@code null} when the
         * query is grounded, when its distinctive-token set is empty, or on every tool that is not
         * a lexical search.
         *
         * <p>APPENDED, following {@code tokenizationMode}'s precedent exactly — never leading. A
         * leading component would reorder the response for two tools, which feature 339 recorded as
         * belonging to {@code #55} rather than to this change.
         *
         * <p>Populated on the ONE shared construction path, so MCP {@code search_artifacts} and the
         * CLI {@code search} command cannot report different values. Deliberately NOT a diagnostic
         * and, unlike the C-A advisory {@code retrieval.bm25_false_positive_risk}, deliberately not
         * bounded by the served page: it is a query-by-vocabulary fact, so it survives a zero-row or
         * truncated response, which is precisely the limitation this signal was measured against.
         *
         * <p><b>Amended 2026-11-09 (feature 407, FR-014/FR-015):</b> C-A now implies C-B on resolver
         * pages. {@code retrieval.bm25_false_positive_risk} is withheld whenever the subject-seed
         * resolver resolved a subject, so where it IS emitted on such a page no subject resolved; its
         * absence no longer implies an identity anchor on page 1.
         */
        QueryGrounding queryGrounding,
        /**
         * Feature 384 (ROADMAP #277, FR-008): what the verbose-query guard did to this request, or
         * {@code null} when it did nothing — below the threshold, under {@code queryMode:
         * verbatim}, on a blank query, on an artifact-id fast path, and on every tool that is not a
         * lexical search.
         *
         * <p>APPENDED LAST, following {@code tokenizationMode} (351) and {@code queryGrounding}
         * (369) for the reason 369 recorded: a leading component reorders the response for two
         * tools, which belongs to a different row.
         *
         * <p>Populated on the ONE shared construction path, so MCP {@code search_artifacts} and the
         * CLI {@code search} command cannot report different values — which for this signal is not
         * merely tidy, it is the Principle V gate the guard's siting exists to satisfy.
         *
         * <p>Null here means the rendered payload OMITS the key entirely rather than writing
         * {@code null}. That is what keeps an unguarded response byte-identical to the pre-feature
         * build, and it is the same trap 369's javadoc names: {@code LinkedHashMap} records a key
         * whether or not its value is null.
         *
         * <p><b>That omission holds for {@code search_artifacts} and the CLI, which render through a
         * hand-built map — and NOT for {@code structural_search}, which serializes this record
         * directly.</b> There the appended component adds a literal {@code "queryReduction":null},
         * exactly as {@code tokenizationMode} (351) and {@code queryGrounding} (369) already do in the
         * same payload. Feature 384 tried to suppress it with {@code @JsonInclude(NON_NULL)} and
         * reverted: {@code retrieval-core-api} has no Jackson dependency and must not acquire one to
         * tidy a null. The consequence is recorded as a permitted, exactly-asserted delta in
         * {@code QueryGuardScopeIsolationTest} rather than hidden — the ranking, rows and semantics of
         * those tools are untouched, which is what FR-011 protects.
         */
        QueryReduction queryReduction,
        /**
         * Feature 385 (ROADMAP #278, FR-004): the query-shape bounds applied while building this
         * search's query, or {@code null} on every tool that is not a lexical search.
         *
         * <p>Empty and null are different here. {@code null} means "this surface does not report
         * bounds"; an empty list means "this search reported bounds and none fired". Collapsing them
         * would make the absence of a bound indistinguishable from the absence of the feature.
         *
         * <p>The applied bound's CODE also lands in {@code diagnostics}, because that channel is a
         * {@code List<String>} of codes and an agent scanning it must learn WHICH expansion was cut
         * without reading a nested component. This carries the counts the code cannot.
         *
         * <p>Same omission trap as {@code queryReduction} above: an empty or null list omits the key
         * on the hand-built search payload, while {@code structuralSearchOutcome} serializes this
         * record directly and therefore carries a literal null. That delta is asserted, not hidden.
         */
        List<QueryBound> queryBounds
) {
    public AgentNavigationResponse {
        generationId = required(generationId, "generationId");
        data = List.copyOf(data == null ? List.of() : data);
        summary = summary == null ? "" : summary.trim();
        followupHandles = List.copyOf(followupHandles == null ? List.of() : followupHandles);
        if (responseSizeBytes < 0) {
            throw new IllegalArgumentException("responseSizeBytes must be non-negative");
        }
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        if (truncated && continuation == null) {
            throw new IllegalArgumentException("truncated responses require continuation metadata");
        }
        responseConfidence = responseConfidence == null ? ResponseConfidence.neutral() : responseConfidence;
        refinementHints = List.copyOf(refinementHints == null ? List.of() : refinementHints);
        // pageInfo is nullable: populated only for the search_artifacts v1 tool (feature 083);
        // null for the deferred workflow/explain-flow callers that share this record.
    }

    /**
     * Feature 083: a copy of this response with the given {@link PageInfo} attached
     * (used by the search_artifacts shaping path; all other fields preserved verbatim).
     */
    public AgentNavigationResponse<T> withPageInfo(PageInfo pageInfo) {
        return new AgentNavigationResponse<>(generationId, data, summary, followupHandles, truncated,
                responseSizeBytes, continuation, diagnostics, responseConfidence, refinementHints, pageInfo,
                tokenizationMode, queryGrounding, queryReduction, queryBounds);
    }

    /**
     * Feature 351 (FR-016): a copy carrying the served tokenization mode; all other fields verbatim.
     * Applied on the shared search path so both surfaces receive the same value from one place.
     */
    public AgentNavigationResponse<T> withTokenizationMode(String tokenizationMode) {
        return new AgentNavigationResponse<>(generationId, data, summary, followupHandles, truncated,
                responseSizeBytes, continuation, diagnostics, responseConfidence, refinementHints, pageInfo,
                tokenizationMode, queryGrounding, queryReduction, queryBounds);
    }

    /**
     * Feature 384: a copy carrying the guard's report; all other fields verbatim. Applied on the
     * shared search path, the same way {@code withTokenizationMode} is, so both surfaces receive the
     * value from one place rather than each deriving one.
     */
    public AgentNavigationResponse<T> withQueryReduction(QueryReduction queryReduction) {
        return new AgentNavigationResponse<>(generationId, data, summary, followupHandles, truncated,
                responseSizeBytes, continuation, diagnostics, responseConfidence, refinementHints, pageInfo,
                tokenizationMode, queryGrounding, queryReduction, queryBounds);
    }

    /**
     * The pre-384 thirteen-argument shape: no query reduction (null).
     *
     * <p>Appending a component to this record is source-incompatible at every canonical construction
     * site, and there are roughly 87 of them across production and test — 25 in
     * {@code SearchArtifactsToolTest} alone. This overload is what keeps them compiling, exactly as
     * the eleven-, ten-, nine- and eight-argument overloads below did for their features.
     */
    public AgentNavigationResponse(
            String generationId,
            List<T> data,
            String summary,
            List<String> followupHandles,
            boolean truncated,
            int responseSizeBytes,
            ContinuationMetadata continuation,
            List<String> diagnostics,
            ResponseConfidence responseConfidence,
            List<RefinementHint> refinementHints,
            PageInfo pageInfo,
            String tokenizationMode,
            QueryGrounding queryGrounding
    ) {
        this(generationId, data, summary, followupHandles, truncated, responseSizeBytes, continuation, diagnostics,
                responseConfidence, refinementHints, pageInfo, tokenizationMode, queryGrounding, null, null);
    }

    /**
     * The pre-385 fourteen-argument shape: no query bounds (null).
     *
     * <p>Same reason as the overload above it: appending a component is source-incompatible at every
     * canonical construction site, and 385 has no business editing eighty-seven of them to report a
     * signal that is null on all but one path.
     */
    public AgentNavigationResponse(
            String generationId,
            List<T> data,
            String summary,
            List<String> followupHandles,
            boolean truncated,
            int responseSizeBytes,
            ContinuationMetadata continuation,
            List<String> diagnostics,
            ResponseConfidence responseConfidence,
            List<RefinementHint> refinementHints,
            PageInfo pageInfo,
            String tokenizationMode,
            QueryGrounding queryGrounding,
            QueryReduction queryReduction
    ) {
        this(generationId, data, summary, followupHandles, truncated, responseSizeBytes, continuation, diagnostics,
                responseConfidence, refinementHints, pageInfo, tokenizationMode, queryGrounding, queryReduction,
                null);
    }

    /** The pre-351 eleven-argument shape: no served tokenization mode (null). */
    public AgentNavigationResponse(
            String generationId,
            List<T> data,
            String summary,
            List<String> followupHandles,
            boolean truncated,
            int responseSizeBytes,
            ContinuationMetadata continuation,
            List<String> diagnostics,
            ResponseConfidence responseConfidence,
            List<RefinementHint> refinementHints,
            PageInfo pageInfo
    ) {
        this(generationId, data, summary, followupHandles, truncated, responseSizeBytes, continuation, diagnostics,
                responseConfidence, refinementHints, pageInfo, null, null, null, null);
    }

    public AgentNavigationResponse(
            String generationId,
            List<T> data,
            String summary,
            List<String> followupHandles,
            boolean truncated,
            int responseSizeBytes,
            ContinuationMetadata continuation,
            List<String> diagnostics,
            ResponseConfidence responseConfidence,
            List<RefinementHint> refinementHints
    ) {
        this(generationId, data, summary, followupHandles, truncated, responseSizeBytes, continuation, diagnostics,
                responseConfidence, refinementHints, null, null, null, null);
    }

    public AgentNavigationResponse(
            String generationId,
            List<T> data,
            String summary,
            List<String> followupHandles,
            boolean truncated,
            int responseSizeBytes,
            ContinuationMetadata continuation,
            List<String> diagnostics,
            ResponseConfidence responseConfidence
    ) {
        this(generationId, data, summary, followupHandles, truncated, responseSizeBytes, continuation, diagnostics,
                responseConfidence, List.of(), null, null, null, null);
    }

    public AgentNavigationResponse(
            String generationId,
            List<T> data,
            String summary,
            List<String> followupHandles,
            boolean truncated,
            int responseSizeBytes,
            ContinuationMetadata continuation,
            List<String> diagnostics
    ) {
        this(generationId, data, summary, followupHandles, truncated, responseSizeBytes, continuation, diagnostics,
                ResponseConfidence.neutral());
    }

    public boolean fitsWithin(int maxResponseSize) {
        if (maxResponseSize <= 0) {
            throw new IllegalArgumentException("maxResponseSize must be positive");
        }
        return responseSizeBytes <= maxResponseSize;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
