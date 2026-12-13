package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.QueryGrounding;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 516 (plan D5, spec amendment A1): the facade's response rebuild keeps 507's grounding carrier. Before
 * 516 both rebuilds used constructors without {@code queryGrounding}, so a grounding-arm page lost its
 * {@code noExactMatch} on MCP while the CLI, which passes the response through untouched, kept it.
 */
class McpFacadeRebuildGroundingTest {

    private static final String SUMMARY = "2 ranked result(s); none is named by the request (noExactMatch)";

    private static AgentNavigationResponse<RankedResult> markedPage() {
        List<RankedResult> rows = List.of(
                new RankedResult("java.class:com.acme.LedgerA", "java.class:com.acme.LedgerA", "LedgerA",
                        "com.acme.LedgerA", MatchPhase.BM25, 1, 1.0, List.of("name"), "src/LedgerA.java:L1", true,
                        "fixture", Confidence.HEURISTIC),
                new RankedResult("java.class:com.acme.LedgerB", "java.class:com.acme.LedgerB", "LedgerB",
                        "com.acme.LedgerB", MatchPhase.GRAPH, 2, 0.5, List.of("name"), "src/LedgerB.java:L1", true,
                        "fixture", Confidence.EXACT));
        PageInfo info = new PageInfo(2, 2, false, 0, null, 400, 100);
        RefinementHint hint = new RefinementHint(io.effective.retrieval.core.api.model.SearchDiagnosticCodes.NO_EXACT_MATCH,
                Map.of("tool", "resolve_symbol", "name", "LedgerXqz"), "resolve_symbol on this name.");
        return new AgentNavigationResponse<>("gen-516", rows, SUMMARY, List.of("java.class:com.acme.LedgerA"), false,
                400, null, List.of("search.graph_expansion_applied"),
                ResponseConfidenceCalculator.fromRequestMatchedRows(rows), List.of(hint), info, "identifier-aware",
                new QueryGrounding("gen-516", List.of("ledgerxqz"), "No indexed artifact contains ledgerxqz."));
    }

    @Test
    void theRebuildKeepsTheGroundingAndEveryComponentItIsNotAskedToChange() {
        AgentNavigationResponse<RankedResult> page = markedPage();
        List<String> diagnostics = List.of("search.graph_expansion_applied", "index.indexing_in_progress");

        AgentNavigationResponse<RankedResult> rebuilt = McpRetrievalFacade.rebuiltWith(page, diagnostics, null);

        assertThat(rebuilt.queryGrounding()).isEqualTo(page.queryGrounding());
        assertThat(rebuilt.tokenizationMode()).isEqualTo("identifier-aware");
        assertThat(rebuilt.diagnostics()).isEqualTo(diagnostics);
        assertThat(rebuilt.pageInfo()).isNull();
        assertThat(rebuilt.generationId()).isEqualTo(page.generationId());
        assertThat(rebuilt.data()).isEqualTo(page.data());
        assertThat(rebuilt.summary()).isEqualTo(SUMMARY);
        assertThat(rebuilt.followupHandles()).isEqualTo(page.followupHandles());
        assertThat(rebuilt.truncated()).isEqualTo(page.truncated());
        assertThat(rebuilt.responseSizeBytes()).isEqualTo(page.responseSizeBytes());
        assertThat(rebuilt.continuation()).isEqualTo(page.continuation());
        assertThat(rebuilt.responseConfidence()).isEqualTo(page.responseConfidence());
        assertThat(rebuilt.refinementHints()).isEqualTo(page.refinementHints());
    }

    @Test
    void theRebuildTakesTheGivenPageInfo() {
        AgentNavigationResponse<RankedResult> page = markedPage();

        AgentNavigationResponse<RankedResult> rebuilt = McpRetrievalFacade.rebuiltWith(page, page.diagnostics(),
                page.pageInfo());

        assertThat(rebuilt.pageInfo()).isEqualTo(page.pageInfo());
        assertThat(rebuilt).isEqualTo(page);
    }

    @Test
    void theRebuiltPageStillServesTheMarker() {
        AgentNavigationResponse<RankedResult> rebuilt = McpRetrievalFacade.rebuiltWith(markedPage(),
                List.of("index.indexing_in_progress"), null);

        Map<String, Object> payload = SearchArtifactsTool.toPayload(rebuilt, DetailLevel.STANDARD);

        assertThat(payload).containsKey("queryGrounding").containsEntry("noExactMatch", true)
                .containsEntry("summary", SUMMARY);
    }
}
