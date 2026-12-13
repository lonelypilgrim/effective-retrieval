package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Round-trip correctness test for the MCP 2024-11-05 tools/call envelope.
 *
 * <p>Verifies that payloads containing JSON-special characters (double-quote, backslash,
 * ASCII tab \t, ASCII newline \n) survive the wrapping-and-unwrapping cycle without
 * corruption. Spec FR-001 / data-model.md E1 validity rule.
 */
class McpToolsCallContentEnvelopeRoundTripTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The diagnostic message used in tests — contains all four JSON-special character classes:
     * embedded double-quote, backslash, ASCII tab, ASCII newline.
     */
    private static final String SPECIAL_CHAR_MESSAGE = "Path is \"D:\\projects\\test\"\t(resolved\nok)";

    @Test
    void jsonSpecialCharactersInPayloadSurviveEnvelopeRoundTrip() throws Exception {
        // Given: a representative index_status-like Map payload containing JSON-special characters.
        Map<String, Object> diagnosticEntry = Map.of(
                "code", "test.special",
                "severity", "WARN",
                "message", SPECIAL_CHAR_MESSAGE
        );
        Map<String, Object> payload = Map.of(
                "state", "SUCCEEDED",
                "freshness", "FRESH",
                "artifactGenerationId", "gen-1",
                "diagnostics", List.of(diagnosticEntry)
        );

        // When: a gateway tool wraps this payload via wrapToolCallResult
        // and the full frame is serialized, then the response is parsed and the inner text re-parsed.
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(McpEntrypointFixture.descriptor("index_status", "mcp/tools/index_status.schema.json"),
                input -> payload);

        String frame = McpEntrypointFixture.frame(
                "{\"jsonrpc\":\"2.0\",\"id\":\"r1\",\"method\":\"tools/call\",\"params\":{\"name\":\"index_status\",\"arguments\":{}}}");
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(gateway, frame);

        assertThat(invocation.exitCode()).isZero();
        assertThat(McpEntrypointFixture.stderrWithoutShutdownDiagnostic(invocation.stderr())).isEmpty();

        // Parse the outer Content-Length-framed response
        List<JsonNode> responses = McpEntrypointFixture.responses(invocation.stdout());
        assertThat(responses).hasSize(1);
        JsonNode response = responses.get(0);

        // Then: outer envelope has result.content[0].type == "text"
        JsonNode content = response.path("result").path("content");
        assertThat(content.isArray()).as("result.content is array").isTrue();
        assertThat(content).hasSize(1);
        assertThat(content.get(0).path("type").textValue())
                .as("result.content[0].type must be \"text\"")
                .isEqualTo("text");

        // And: inner text parses back to a JSON object
        String text = content.get(0).path("text").textValue();
        assertThat(text).as("result.content[0].text must be non-null").isNotNull();

        // CRITICAL: the outer JSON must not be malformed — JSON.readTree must succeed
        JsonNode inner = JSON.readTree(text);
        assertThat(inner.isObject()).as("inner text parses to JSON object").isTrue();

        // And: the special-character message survives the round-trip without corruption
        JsonNode diagnostics = inner.path("diagnostics");
        assertThat(diagnostics.isArray()).as("inner diagnostics is array").isTrue();
        assertThat(diagnostics).hasSize(1);
        String recoveredMessage = diagnostics.get(0).path("message").textValue();
        assertThat(recoveredMessage)
                .as("special-character message must round-trip without corruption")
                .isEqualTo(SPECIAL_CHAR_MESSAGE);

        // Verify each special character class individually
        assertThat(recoveredMessage).contains("\"");         // embedded double-quote
        assertThat(recoveredMessage).contains("\\");         // backslash
        assertThat(recoveredMessage).contains("\t");         // ASCII tab (control char)
        assertThat(recoveredMessage).contains("\n");         // ASCII newline (control char)
    }

    @Test
    void multipleToolResultTypesAllWrapCorrectly() throws Exception {
        // Given: a gateway with three tools returning different result types (Map, List, scalar)
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(McpEntrypointFixture.descriptor("tool_map", "mcp/tools/index_status.schema.json"),
                input -> Map.of("key", "value", "nested", Map.of("a", 1)));
        gateway.register(McpEntrypointFixture.descriptor("tool_list", "mcp/tools/index_status.schema.json"),
                input -> List.of("item1", "item2"));
        gateway.register(McpEntrypointFixture.descriptor("tool_scalar", "mcp/tools/index_status.schema.json"),
                input -> "plain text result");

        String mapFrame = McpEntrypointFixture.frame(
                "{\"jsonrpc\":\"2.0\",\"id\":\"m\",\"method\":\"tools/call\",\"params\":{\"name\":\"tool_map\",\"arguments\":{}}}");
        String listFrame = McpEntrypointFixture.frame(
                "{\"jsonrpc\":\"2.0\",\"id\":\"l\",\"method\":\"tools/call\",\"params\":{\"name\":\"tool_list\",\"arguments\":{}}}");
        String scalarFrame = McpEntrypointFixture.frame(
                "{\"jsonrpc\":\"2.0\",\"id\":\"s\",\"method\":\"tools/call\",\"params\":{\"name\":\"tool_scalar\",\"arguments\":{}}}");

        // When
        for (String frame : List.of(mapFrame, listFrame, scalarFrame)) {
            McpEntrypointFixture.Invocation inv = McpEntrypointFixture.invoke(gateway, frame);
            List<JsonNode> responses = McpEntrypointFixture.responses(inv.stdout());
            assertThat(responses).hasSize(1);
            JsonNode resp = responses.get(0);

            // Then: every tool response has result.content[0].type == "text"
            JsonNode content = resp.path("result").path("content");
            assertThat(content.isArray()).as("content is array for frame " + frame).isTrue();
            assertThat(content.get(0).path("type").textValue())
                    .as("type is 'text' for frame " + frame)
                    .isEqualTo("text");
            // And: inner text is parseable JSON
            String innerText = content.get(0).path("text").textValue();
            assertThat(innerText).isNotNull();
            JSON.readTree(innerText); // Must not throw
        }
    }
}
