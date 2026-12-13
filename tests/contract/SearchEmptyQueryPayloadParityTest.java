package contract;

import static org.assertj.core.api.Assertions.assertThat;

import fixtures.EnvelopeShapeFixtures;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 257 (T011b / TQ-001(g) / US1 AS4 / FR-008): the MCP {@code search_artifacts} surface and the
 * CLI {@code search "" --kind ...} surface emit a byte/structurally-IDENTICAL {@code diagnostics} +
 * {@code refinementHints} block on the empty-query path. Both surfaces render through the single shared
 * {@link SearchArtifactsTool#toPayload} over the SAME {@link RetrievalService}, so this drives both
 * facades and asserts the rendered diagnostic blocks are equal AND carry the new code + coupled hint —
 * for BOTH the empty-string ({@code ""}) and the whitespace ({@code "   "}) positional.
 */
class SearchEmptyQueryPayloadParityTest {

    @TempDir
    Path projectRoot;

    @Test
    void emptyStringQueryDiagnosticsBlockIsByteIdenticalAcrossMcpAndCli() throws Exception {
        assertParityOnEmptyQuery("");
    }

    @Test
    void whitespaceQueryDiagnosticsBlockIsByteIdenticalAcrossMcpAndCli() throws Exception {
        assertParityOnEmptyQuery("   ");
    }

    private void assertParityOnEmptyQuery(String query) throws Exception {
        // Given an indexed synthetic corpus (one shared service, CURRENT after index).
        EnvelopeShapeFixtures.writeSyntheticProject(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        cli.index(projectRoot);

        // When the empty/blank query flows through both surfaces with the same kindFilter.
        AgentNavigationResponse<RankedResult> cliResponse =
                cli.searchForAgent(query, null, null, controls());
        AgentNavigationResponse<RankedResult> mcpResponse =
                mcp.searchArtifactsForAgent(query, null, null, controls());

        Map<String, Object> cliPayload = SearchArtifactsTool.toPayload(cliResponse, DetailLevel.STANDARD);
        Map<String, Object> mcpPayload = SearchArtifactsTool.toPayload(mcpResponse, DetailLevel.STANDARD);

        // Then the diagnostics and refinementHints blocks are structurally identical across surfaces ...
        assertThat(cliPayload.get("diagnostics")).isEqualTo(mcpPayload.get("diagnostics"));
        assertThat(cliPayload.get("refinementHints")).isEqualTo(mcpPayload.get("refinementHints"));

        // ... and carry the new code + the coupled get_architecture hint (the empty-query contract).
        @SuppressWarnings("unchecked")
        var diagnostics = (java.util.List<String>) cliPayload.get("diagnostics");
        assertThat(diagnostics).contains(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        @SuppressWarnings("unchecked")
        var hints = (java.util.List<Map<String, Object>>) cliPayload.get("refinementHints");
        assertThat(hints)
                .filteredOn(h -> SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION.equals(h.get("reason")))
                .singleElement()
                .satisfies(h -> {
                    assertThat(h.get("suggestedPatch")).isEqualTo(Map.of("tool", "get_architecture"));
                    assertThat((String) h.get("expectedEffect")).contains("get_architecture");
                });
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 65536, 8, 8, 200, true,
                java.util.Set.of(), java.util.Set.of());
    }
}
