package io.effective.retrieval.tests.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.mcp.tools.StructuralSearchTool;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 294 (T031/RC-003) — MCP/CLI parity spot-checks for xml.element search surfaces. */
class XmlFallbackMcpCliParitySpotCheckTest {

    @TempDir
    Path projectRoot;

    private McpRetrievalFacade mcp;
    private RetrievalCliFacade cli;

    @BeforeEach
    void setUp() throws Exception {
        XmlFallbackIntegrationFixture.copyClasspathResource(projectRoot,
                "xmlfallback/opencms-system.xml", "config/opencms-system.xml");
        RetrievalService service = XmlFallbackIntegrationFixture.indexWithXmlFallback(projectRoot,
                List.of("**/opencms-system.xml"));
        mcp = new McpRetrievalFacade(service);
        cli = new RetrievalCliFacade(service);
    }

    @Test
    void searchArtifactsPayloadMatchesAcrossMcpAndCli() {
        AgentNavigationResponse<RankedResult> mcpResponse = mcp.searchArtifactsForAgent(
                "loginmanager", "xml.element", null, RetrievalControls.defaults());
        AgentNavigationResponse<RankedResult> cliResponse = cli.searchForAgent(
                "loginmanager", "xml.element", null, RetrievalControls.defaults());
        String mcpJson = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(mcpResponse, DetailLevel.STANDARD));
        String cliJson = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(cliResponse, DetailLevel.STANDARD));
        assertThat(cliJson).isEqualTo(mcpJson);
        assertThat(mcpJson).contains("loginmanager");
    }

    @Test
    void structuralSearchPayloadMatchesAcrossMcpAndCli() {
        StructuralSearchRequest request = new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "xml.element"), new Leaf("tag", "loginmanager"))));
        StructuralSearchOutcome mcpOutcome = mcp.structuralSearch(request);
        StructuralSearchOutcome cliOutcome = cli.structuralSearch(request);
        String mcpJson = ResponseJson.toJson(StructuralSearchTool.toPayload(mcpOutcome, DetailLevel.STANDARD));
        String cliJson = ResponseJson.toJson(StructuralSearchTool.toPayload(cliOutcome, DetailLevel.STANDARD));
        assertThat(cliJson).isEqualTo(mcpJson);
        assertThat(mcpJson).contains("loginmanager");
    }
}
