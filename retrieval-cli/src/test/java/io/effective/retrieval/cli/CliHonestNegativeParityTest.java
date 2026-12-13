package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.commands.SearchCommand;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 507 (FR-009, T010): the CLI carries {@code noExactMatch} under the same rule as MCP, on both
 * {@code search} and {@code resolve}, in both directions (a firing name and a name that exists), and the text
 * rendering of {@code search} prints its one line right after the grounding lines.
 */
class CliHonestNegativeParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private RetrievalService service() {
        return ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:com.acme.order.SubmitOrderAction", "SubmitOrderAction",
                        "com.acme.order.SubmitOrderAction")));
    }

    private static AgentNavigationResponse<RankedResult> respond(RetrievalService service, String query) {
        SearchCommand command = new SearchCommand(query, null, null, 0.0, 10, 65536);
        return service.searchArtifactsForAgent(query, null, null, command.toControls(DetailLevel.FULL));
    }

    @Test
    void searchJsonAndTextCarryTheMarkerOnlyWhenItFires() throws Exception {
        RetrievalService service = service();

        AgentNavigationResponse<RankedResult> firing = respond(service, "orderExportV2Action");
        Map<String, Object> payload = SearchArtifactsTool.toPayload(firing, DetailLevel.FULL, false);
        assertThat(payload).containsEntry("noExactMatch", true);
        String text = new SearchCommand("orderExportV2Action", null, null, 0.0, 10, 65536).render(firing);
        List<String> lines = text.lines().toList();
        int grounding = lines.indexOf(lines.stream().filter(l -> l.startsWith("Grounding: ")).findFirst().orElseThrow());
        assertThat(lines.get(grounding + 1)).startsWith("  checkedTokens=");
        assertThat(lines.get(grounding + 2)).isEqualTo("NoExactMatch: true");

        AgentNavigationResponse<RankedResult> silent = respond(service, "SubmitOrderAction");
        assertThat(SearchArtifactsTool.toPayload(silent, DetailLevel.FULL, false)).doesNotContainKey("noExactMatch");
        assertThat(new SearchCommand("SubmitOrderAction", null, null, 0.0, 10, 65536).render(silent))
                .doesNotContain("NoExactMatch");
    }

    @Test
    void resolveCliJsonEqualsMcpInBothDirections() throws Exception {
        RetrievalService service = service();

        String none = runResolve(service, "orderExportV2Action");
        assertThat(none).isEqualTo(mcpJson(service, "orderExportV2Action"));
        assertThat(JSON.readTree(none).path("noExactMatch").booleanValue()).isTrue();

        String unique = runResolve(service, "SubmitOrderAction");
        assertThat(unique).isEqualTo(mcpJson(service, "SubmitOrderAction"));
        JsonNode node = JSON.readTree(unique);
        assertThat(node.has("unique")).isTrue();
        assertThat(node.has("noExactMatch")).isFalse();
    }

    /**
     * Amendment A1: a class named {@code Export} makes 369's grounding silent on {@code orderExportV2Action}
     * (the constituent {@code export} is an indexed name), so the marker comes from the name arm, and both
     * surfaces print it where the grounding would stand.
     */
    @Test
    void theNameArmCarriesTheMarkerOnBothSurfacesWhereGroundingWouldStand() throws Exception {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:com.acme.order.SubmitOrderAction", "SubmitOrderAction",
                        "com.acme.order.SubmitOrderAction"),
                ResolveCliTestSupport.javaClass("java.class:com.acme.billing.Export", "Export",
                        "com.acme.billing.Export")));
        AgentNavigationResponse<RankedResult> firing = respond(service, "orderExportV2Action");
        assertThat(firing.queryGrounding()).as("369 is silent: export is an indexed name").isNull();
        Map<String, Object> payload = SearchArtifactsTool.toPayload(firing, DetailLevel.FULL, false);
        assertThat(payload).containsEntry("noExactMatch", true);
        List<String> keys = new java.util.ArrayList<>(payload.keySet());
        assertThat(keys.get(keys.indexOf("noExactMatch") - 1)).isEqualTo("tokenizationMode");
        List<String> lines = new SearchCommand("orderExportV2Action", null, null, 0.0, 10, 65536).render(firing)
                .lines().toList();
        int tokenization = lines.indexOf(lines.stream().filter(l -> l.startsWith("Tokenization: ")).findFirst()
                .orElseThrow());
        assertThat(lines.get(tokenization + 1)).isEqualTo("NoExactMatch: true");
        assertThat(lines).noneMatch(l -> l.startsWith("Grounding: "));
    }

    private static String runResolve(RetrievalService service, String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"resolve", "--format", "json", "--name", name},
                new RetrievalCliFacade(service), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8).trim();
    }

    private static String mcpJson(RetrievalService service, String name) {
        ResolveSymbolTool.Parsed parsed = ResolveSymbolTool.parse(Map.of("name", name));
        return ResponseJson.toJson(ResolveSymbolTool.toPayload(
                new McpRetrievalFacade(service).resolveSymbol(parsed.request())));
    }
}
