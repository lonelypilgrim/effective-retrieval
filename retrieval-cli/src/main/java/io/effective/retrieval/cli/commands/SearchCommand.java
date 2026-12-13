package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.Set;

public record SearchCommand(
        String query,
        String kind,
        String module,
        String cursor,
        double minScore,
        int maxResults,
        int maxResponseSize,
        int maxHops,
        int maxDepth,
        int bm25MaxCandidates,
        boolean includeLowConfidence,
        Set<String> allowedLinkTypes,
        Set<String> intermediateKinds,
        QueryFilters queryFilters
) {
    public SearchCommand(String query, String kind, String module, double minScore, int maxResults, int maxResponseSize) {
        this(query, kind, module, null, minScore, maxResults, maxResponseSize, 8, 8, 200, true, Set.of(), Set.of(),
                QueryFilters.empty());
    }

    public SearchCommand(String query, String kind, String module, String cursor,
            double minScore, int maxResults, int maxResponseSize) {
        this(query, kind, module, cursor, minScore, maxResults, maxResponseSize, 8, 8, 200,
                true, Set.of(), Set.of(), QueryFilters.empty());
    }

    public SearchCommand(String query, String kind, String module, String cursor,
            double minScore, int maxResults, int maxResponseSize, QueryFilters queryFilters) {
        this(query, kind, module, cursor, minScore, maxResults, maxResponseSize, 8, 8, 200,
                true, Set.of(), Set.of(), queryFilters);
    }

    public SearchCommand(String query, String kind, String module, double minScore, int maxResults,
            int maxResponseSize, int maxHops, int maxDepth, int bm25MaxCandidates,
            boolean includeLowConfidence, Set<String> allowedLinkTypes, Set<String> intermediateKinds) {
        this(query, kind, module, null, minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, QueryFilters.empty());
    }

    public SearchCommand {
        if (minScore < 0.0 || minScore > 1.0) {
            throw new IllegalArgumentException("minScore must be between 0 and 1");
        }
        if (maxResults <= 0 || maxResponseSize <= 0 || maxHops <= 0 || maxDepth <= 0 || bm25MaxCandidates <= 0) {
            throw new IllegalArgumentException("search bounds must be positive");
        }
        cursor = cursor == null || cursor.isBlank() ? null : cursor.trim();
        allowedLinkTypes = Set.copyOf(allowedLinkTypes == null ? Set.of() : allowedLinkTypes);
        intermediateKinds = Set.copyOf(intermediateKinds == null ? Set.of() : intermediateKinds);
        queryFilters = queryFilters == null ? QueryFilters.empty() : queryFilters;
    }

    public RetrievalControls toControls() {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, DetailLevel.FULL, queryFilters);
    }

    /** Feature 083/179: controls carrying the requested detail level (SUMMARY|STANDARD|FULL). 091a: + query filters. */
    public RetrievalControls toControls(DetailLevel detailLevel) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters);
    }

    public String render(AgentNavigationResponse<RankedResult> response) {
        StringBuilder output = new StringBuilder();
        output.append(response.summary()).append('\n');
        output.append("Confidence: highest=").append(response.responseConfidence().highest())
                .append(", lowest=").append(response.responseConfidence().lowest())
                .append(", counts=").append(response.responseConfidence().countsByBand());
        // Feature 516 (FR-006): the JSON form's responseConfidence.excludedGraphRows, by the same helper.
        int excludedGraphRows = ResponseConfidenceCalculator.uncountedRows(response.data(),
                response.responseConfidence());
        if (excludedGraphRows >= 1) {
            output.append(", excludedGraphRows=").append(excludedGraphRows);
        }
        output.append('\n');
        // Feature 351 (FR-016/RC-003): the tokenization mode of the index that SERVED this response.
        // RC-003 requires BOTH surfaces to expose it; without this line only MCP did, and the CLI
        // operator had no way to tell which analysis chain produced the result set they are reading --
        // which is the whole point of the field, since the two modes answer the same query differently.
        // Null on a MADD-deferral/error envelope and on a pre-351 response: suppressed rather than
        // rendered as "null", matching how matchedTokens suppresses its empty case just below.
        if (response.tokenizationMode() != null) {
            output.append("Tokenization: ").append(response.tokenizationMode()).append('\n');
        }
        // Feature 369 (FR-023, branch D1): the SECOND emit site. Same `!= null` shape as the line
        // above, and suppressed rather than rendered as "null" for the same reason. The value is
        // read off the SAME AgentNavigationResponse the MCP payload reads, computed once on the
        // shared read-model path, so the two surfaces cannot report different things.
        // Feature 384 (FR-008): the guard's report, immediately before the grounding line so a
        // reader sees WHAT was searched before WHY it grounded. Absent entirely when the guard did
        // nothing, exactly as the MCP payload omits the key.
        if (response.queryReduction() != null) {
            var reduction = response.queryReduction();
            output.append("Reduction: ").append(reduction.mode())
                    .append(" (").append(reduction.reason()).append(") — searched ")
                    .append(reduction.extractedTermCount()).append(" identifier term(s) of ")
                    .append(reduction.originalLength()).append(" code points\n");
            output.append("  executedQuery=").append(reduction.executedQuery()).append('\n');
        }
        if (response.queryGrounding() != null) {
            output.append("Grounding: ").append(response.queryGrounding().statement()).append('\n');
            output.append("  checkedTokens=").append(response.queryGrounding().checkedTokens())
                    .append('\n');
            // Feature 507 (FR-009): the JSON form's noExactMatch, keyed on the same field.
            output.append("NoExactMatch: true").append('\n');
        } else if (io.effective.retrieval.mcp.tools.SearchArtifactsTool.carriesNameArmPointer(response)) {
            // Amendment A1: the name arm's marker, where the grounding lines would stand.
            output.append("NoExactMatch: true").append('\n');
        }
        for (RankedResult result : response.data()) {
            output.append("  [").append(result.rank()).append("] ")
                    .append(result.artifactId()).append(" (")
                    .append(result.matchPhase()).append(", confidence=")
                    .append(result.confidence()).append(")").append('\n');
            // 052 FR-008: render expansion-driven matched tokens when present.
            // Empty matchedTokens (the pre-052 / no-expansion case) is suppressed
            // to keep the operator's terminal noise low.
            if (!result.matchedTokens().isEmpty()) {
                output.append("      matchedTokens=").append(result.matchedTokens()).append('\n');
            }
        }
        if (response.continuation() != null) {
            // Feature 131 (FR-008): name the canonical cursor field in the rendered output so an operator/
            // agent knows pageInfo.cursor is the value to pass back via --cursor.
            output.append("Continuation: pageInfo.cursor=").append(response.continuation().cursor())
                    .append(", offset=").append(response.continuation().offset())
                    .append(", hasMore=").append(response.continuation().hasMore()).append('\n');
            // Feature 386 (RC-005): this renderer prints the follow-up COMMAND verbatim, so a
            // symbolic echo needs the count that explains it -- the placeholder says THAT something
            // was withheld, not how much.
            //
            // It is NOT the live `er search` path: JavaRetrievalCli:485 renders through
            // SearchResultsRenderer, and this class is reached only from tests (SearchResultsRenderer
            // records the same fact). An earlier version of this comment, and one in that renderer,
            // each described the other as the live surface. Kept anyway: it costs four lines, and a
            // renderer that prints a placeholder without saying why is a trap for whoever wires this
            // class up next.
            if (response.continuation().omittedQueryCharacters() != null) {
                output.append("  (follow-up echo shortened: ")
                        .append(response.continuation().omittedQueryCharacters())
                        .append(" character(s) of the executed query withheld; paging is unaffected)\n");
            }
            if (response.continuation().followupQuery() != null) {
                output.append("  ").append(response.continuation().followupQuery()).append('\n');
            }
            for (String hint : response.continuation().narrowingHints()) {
                output.append("  hint: ").append(hint).append('\n');
            }
        }
        if (!response.refinementHints().isEmpty()) {
            output.append("Refinement hints:").append('\n');
            response.refinementHints().forEach(hint -> output.append("  ")
                    .append(hint.reason()).append(" patch=")
                    .append(hint.suggestedPatch()).append(" effect=")
                    .append(hint.expectedEffect()).append('\n'));
        }
        if (!response.diagnostics().isEmpty()) {
            output.append("Diagnostics:").append('\n');
            response.diagnostics().forEach(diagnostic -> output.append("  ").append(diagnostic).append('\n'));
        }
        return output.toString();
    }
}
