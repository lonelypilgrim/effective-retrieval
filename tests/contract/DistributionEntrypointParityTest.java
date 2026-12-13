package contract;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DistributionEntrypointParityTest {
    @Test
    void cliAndMcpEntrypointsPreserveSearchConfidenceAndContinuationFields() throws Exception {
        CapturingFacade cliFacade = new CapturingFacade();
        ByteArrayOutputStream cliOut = new ByteArrayOutputStream();

        // 126: use --format plain for the human text rendering (default is now strict JSON)
        int cliExit = JavaRetrievalCli.execute(
                new String[] {"search", "order", "--max-results", "1", "--format", "plain"}, cliFacade,
                new PrintStream(cliOut, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        McpToolGateway gateway = gateway();
        JsonNode mcpResult = toolCallContent(responses(invoke(gateway,
                frame("""
                        {"jsonrpc":"2.0","id":"search","method":"tools/call","params":{"name":"search_artifacts","arguments":{"query":"order","maxResults":1}}}
                        """)).stdout()).get(0));

        assertThat(cliExit).isZero();
        // 126: --format plain uses SearchResultsRenderer. Assert BOTH the artifact id AND the
        // per-result confidence so the CLI still participates in cross-surface confidence parity
        // (the renderer emits a `confidence=EXACT` line per result).
        String cliText = cliOut.toString(StandardCharsets.UTF_8);
        assertThat(cliText).contains("java.class:OrderService");
        assertThat(cliText).contains("confidence=EXACT");
        assertThat(mcpResult.path("responseConfidence").path("highest").textValue()).isEqualTo("EXACT");
        assertThat(mcpResult.path("continuation").path("cursor").textValue()).isEqualTo("next");
        assertThat(mcpResult.path("truncated").booleanValue()).isFalse();
    }

    @Test
    void statusAndDiagnosticsEntrypointsExposeOperationalFields() throws Exception {
        ByteArrayOutputStream cliOut = new ByteArrayOutputStream();

        // 126: use --format plain for the human text rendering
        int cliStatus = JavaRetrievalCli.execute(new String[] {"status", "--format", "plain"}, new CapturingFacade(),
                new PrintStream(cliOut, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        JsonNode mcpStatus = toolCallContent(responses(invoke(gateway(),
                frame("""
                        {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"index_status","arguments":{}}}
                        """)).stdout()).get(0));

        assertThat(cliStatus).isZero();
        assertThat(cliOut.toString(StandardCharsets.UTF_8)).contains("artifactGenerationId=artifacts-1");
        assertThat(mcpStatus.path("artifactGenerationId").textValue()).isEqualTo("artifacts-1");
        assertThat(mcpStatus.path("freshness").textValue()).isEqualTo("fresh");

        ByteArrayOutputStream diagnosticOut = new ByteArrayOutputStream();
        // 126: use --format plain for the human text rendering (default is now JSON)
        int cliDiagnostics = JavaRetrievalCli.execute(new String[] {"diagnostics", "--format", "plain"},
                new CapturingFacade(),
                new PrintStream(diagnosticOut, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        JsonNode mcpDiagnostics = toolCallContent(responses(invoke(gateway(),
                frame("""
                        {"jsonrpc":"2.0","id":"diagnostics","method":"tools/call","params":{"name":"diagnostics","arguments":{}}}
                        """)).stdout()).get(0));

        assertThat(cliDiagnostics).isZero();
        assertThat(diagnosticOut.toString(StandardCharsets.UTF_8)).contains("narrow_query");
        assertThat(mcpDiagnostics.path("recoveryHintTypes")).anyMatch(node -> node.textValue().equals("narrow_query"));
    }

    @Test
    void mcpEntrypointPreservesGatewayTruncationMetadata() throws Exception {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(new PluginToolDescriptor("huge", "Huge", "mcp/tools/huge.schema.json",
                "mcp/tools/huge.schema.json", 1_200, "FAST", List.of(), List.of(), "SUPPORTED", ""),
                input -> List.of("first", "second", "x".repeat(4_000)));

        JsonNode result = toolCallContent(responses(invoke(gateway,
                frame("""
                        {"jsonrpc":"2.0","id":"huge","method":"tools/call","params":{"name":"huge","arguments":{}}}
                        """)).stdout()).get(0));

        assertThat(result.path("truncated").booleanValue()).isTrue();
        assertThat(result.path("truncation").path("maxResponseSize").intValue()).isEqualTo(1_200);
        assertThat(result.path("diagnostics").get(0).path("code").textValue())
                .isEqualTo("retrieval.response_truncated");
        assertThat(result.path("followUpHints").get(0).path("targetTool").textValue()).isEqualTo("huge");
    }

    // 130: under the compact contract (FR-018, contract invariant 1) an empty search payload OMITS
    // its empty/null shape rather than emitting it explicitly: empty data [], the all-null/empty
    // responseConfidence ({highest:null, lowest:null, countsByBand:{}} → {}), and empty
    // followupHandles [] are all dropped. absent ≡ null ≡ empty, so a consumer reconstructs the
    // empty shape from their absence. The informative summary string is still present.
    @Test
    void emptySearchPayloadOmitsEmptyConfidenceAndFollowupShape() throws Exception {
        JsonNode result = toolCallContent(responses(invoke(gatewayWithEmptySearch(),
                frame("""
                        {"jsonrpc":"2.0","id":"empty","method":"tools/call","params":{"name":"search_artifacts","arguments":{"query":"missing"}}}
                        """)).stdout()).get(0));

        assertThat(result.path("summary").textValue()).isEqualTo("0 ranked result(s)");
        assertThat(result.path("data").isMissingNode()
                || (result.path("data").isArray() && result.path("data").isEmpty())).isTrue();
        // responseConfidence collapses to {} (all members null/empty) and is omitted entirely.
        assertThat(result.path("responseConfidence").isMissingNode()
                || result.path("responseConfidence").isEmpty()).isTrue();
        assertThat(result.path("followupHandles").isMissingNode()
                || (result.path("followupHandles").isArray() && result.path("followupHandles").isEmpty()))
                .isTrue();
    }

    private static McpToolGateway gateway() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(new PluginToolDescriptor("search_artifacts", "Search", "mcp/tools/search_artifacts.schema.json",
                        "mcp/tools/search_artifacts.schema.json", 65_536, "FAST", List.of(), List.of(), "SUPPORTED", ""),
                input -> Map.of(
                        "summary", "1 ranked result(s)",
                        "data", List.of(Map.of("artifactId", "java.class:OrderService")),
                        "responseConfidence", Map.of("highest", "EXACT", "lowest", "EXACT",
                                "countsByBand", Map.of("EXACT", 1)),
                        "continuation", Map.of("cursor", "next", "hasMore", true),
                        "truncated", false));
        gateway.register(new PluginToolDescriptor("index_status", "Status", "mcp/tools/index_status.schema.json",
                        "mcp/tools/index_status.schema.json", 65_536, "FAST", List.of(), List.of(), "SUPPORTED", ""),
                input -> Map.of("artifactGenerationId", "artifacts-1", "graphGenerationId", "graph-1",
                        "freshness", "fresh", "diagnostics", List.of()));
        gateway.register(new PluginToolDescriptor("diagnostics", "Diagnostics", "mcp/tools/diagnostics.schema.json",
                        "mcp/tools/diagnostics.schema.json", 65_536, "FAST", List.of(), List.of(), "SUPPORTED", ""),
                input -> Map.of("recoveryHintTypes", List.of("narrow_query", "continue")));
        return gateway;
    }

    private static McpToolGateway gatewayWithEmptySearch() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(new PluginToolDescriptor("search_artifacts", "Search", "mcp/tools/search_artifacts.schema.json",
                        "mcp/tools/search_artifacts.schema.json", 65_536, "FAST", List.of(), List.of(), "SUPPORTED", ""),
                input -> {
                    Map<String, Object> confidence = new LinkedHashMap<>();
                    confidence.put("highest", null);
                    confidence.put("lowest", null);
                    confidence.put("countsByBand", Map.of());
                    return Map.of(
                            "summary", "0 ranked result(s)",
                            "data", List.of(),
                            "followupHandles", List.of(),
                            "responseConfidence", confidence,
                            "truncated", false);
                });
        return gateway;
    }

    private static String frame(String json) {
        return "Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + json;
    }

    private static Invocation invoke(McpToolGateway gateway, String frames) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = io.effective.retrieval.mcp.McpServerMain.serve(
                new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8)),
                stdout,
                new PrintStream(stderr, true, StandardCharsets.UTF_8),
                gateway);
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    private static List<JsonNode> responses(String stdout) throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        List<JsonNode> responses = new ArrayList<>();
        int offset = 0;
        while (offset < stdout.length()) {
            int headerEnd = stdout.indexOf("\r\n\r\n", offset);
            String header = stdout.substring(offset, headerEnd);
            int contentLength = Integer.parseInt(header.substring("Content-Length: ".length()).trim());
            int bodyStart = headerEnd + 4;
            responses.add(json.readTree(stdout.substring(bodyStart, bodyStart + contentLength)));
            offset = bodyStart + contentLength;
        }
        return responses;
    }

    private static JsonNode toolCallContent(JsonNode response) throws Exception {
        String text = response.path("result").path("content").get(0).path("text").textValue();
        java.util.Objects.requireNonNull(text, "result.content[0].text is null in: " + response);
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(text);
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    private static final class CapturingFacade extends RetrievalCliFacade {
        CapturingFacade() {
            super(new RetrievalService());
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query,
                String kindFilter,
                String moduleFilter,
                RetrievalControls controls
        ) {
            RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                    "OrderService", "example.OrderService", MatchPhase.EXACT, 1, 1.0,
                    List.of("qualifiedName"), "src/OrderService.java:L1-L20", true,
                    "Exact artifact match", Confidence.EXACT);
            return new AgentNavigationResponse<>("generation-1", List.of(result), "1 ranked result(s)",
                    List.of(result.artifactId()), false, 512, null, List.of(),
                    ResponseConfidenceCalculator.fromRankedResults(List.of(result)));
        }

        @Override
        public io.effective.retrieval.core.api.model.RetrievalStatus status() {
            return new io.effective.retrieval.core.api.model.RetrievalStatus("artifacts-1", "graph-1", "fresh",
                    List.of());
        }
    }
}
