package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 392 (T009, US1, RC-003, TQ-006 f): the refusal is the SAME page on MCP and on the CLI,
 * byte for byte, under both modes.
 *
 * <p>Driven through the two facades, never the service twice -- a ceiling sited in the MCP tool
 * would refuse on one arm and serve on the other, and a test that called the service twice would
 * compare the shared path with itself (384's parity rule).
 */
class QueryCeilingMcpCliParityTest {

    private static final String OVER = QueryGuardBaselineFixture.ceilingQuery(208_007);

    @TempDir
    Path projectRoot;

    private static RetrievalControls mode(String queryMode) {
        return QueryGuardBaselineFixture.controls().withQueryMode(queryMode);
    }

    private static Map<String, Object> toolArgs(String queryMode) {
        return Map.of("query", OVER, "maxResults", 20, "maxResponseSize", 1_000_000,
                "minScore", 0.0, "queryMode", queryMode);
    }

    private static String json(AgentNavigationResponse<RankedResult> response) {
        return ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
    }

    @Test
    void bothSurfacesRefuseIdenticallyUnderAuto() {
        assertParity("auto");
    }

    @Test
    void bothSurfacesRefuseIdenticallyUnderVerbatim() {
        assertParity("verbatim");
    }

    private void assertParity(String queryMode) {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> mcp =
                new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(toolArgs(queryMode));
        AgentNavigationResponse<RankedResult> cli =
                new RetrievalCliFacade(service).searchForAgent(OVER, null, null, mode(queryMode));

        assertThat(mcp.diagnostics()).containsExactly(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(cli.diagnostics()).containsExactly(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(mcp.data()).isEmpty();
        assertThat(json(cli)).isEqualTo(json(mcp));
    }
}
