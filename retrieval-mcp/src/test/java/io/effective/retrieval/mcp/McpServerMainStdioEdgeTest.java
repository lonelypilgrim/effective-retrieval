package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpServerMainStdioEdgeTest {
    @Test
    void rejectsMissingContentLengthAsParseError() throws Exception {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(), "X-Test: ignored\r\n\r\n{}");

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);

        assertThat(invocation.exitCode()).isZero();
        assertThat(McpEntrypointFixture.stderrWithoutShutdownDiagnostic(invocation.stderr())).isEmpty();
        assertThat(response.path("id").isNull()).isTrue();
        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32700);
        assertThat(response.path("error").path("message").textValue()).contains("missing Content-Length");
    }

    @Test
    void rejectsInvalidContentLengthAsParseError() throws Exception {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(), "Content-Length: nope\r\n\r\n{}");

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);

        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32700);
        assertThat(response.path("error").path("message").textValue()).contains("invalid Content-Length");
    }

    @Test
    void rejectsIncompleteFrameBodyAsParseError() throws Exception {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(), "Content-Length: 99\r\n\r\n{}");

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);

        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32700);
        assertThat(response.path("error").path("message").textValue()).contains("incomplete frame body");
    }

    @Test
    void invalidRequestEnvelopeMapsToInvalidRequest() throws Exception {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(),
                McpEntrypointFixture.frame("""
                        {"jsonrpc":"2.0","id":"invalid","params":{}}
                        """));

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);

        assertThat(response.path("id").textValue()).isEqualTo("invalid");
        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32600);
    }

    @Test
    void notificationRequestsProduceNoStdoutResponse() {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(),
                McpEntrypointFixture.frame("""
                        {"jsonrpc":"2.0","method":"tools/list","params":{}}
                        """));

        assertThat(invocation.exitCode()).isZero();
        assertThat(invocation.stdout()).isEmpty();
        assertThat(McpEntrypointFixture.stderrWithoutShutdownDiagnostic(invocation.stderr())).isEmpty();
    }

    @Test
    void callToolRejectsNonObjectArgumentsAsInvalidParams() throws Exception {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(),
                McpEntrypointFixture.frame("""
                        {"jsonrpc":"2.0","id":"bad-args","method":"tools/call","params":{"name":"search_artifacts","arguments":["not-object"]}}
                        """));

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);

        assertThat(response.path("id").textValue()).isEqualTo("bad-args");
        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32602);
        assertThat(response.path("error").path("message").textValue()).contains("arguments must be an object");
    }

    @Test
    void callToolRejectsMissingNameAsInvalidParams() throws Exception {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(),
                McpEntrypointFixture.frame("""
                        {"jsonrpc":"2.0","id":"missing-name","method":"tools/call","params":{"arguments":{}}}
                        """));

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);

        assertThat(response.path("id").textValue()).isEqualTo("missing-name");
        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32602);
        assertThat(response.path("error").path("message").textValue()).contains("requires name");
    }

    @Test
    void listToolsPreservesGatewayRegistrationOrderAndInlinesInputSchemas() throws Exception {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(descriptor("first_tool"), input -> Map.of("ok", true));
        gateway.register(descriptor("second_tool"), input -> Map.of("ok", true));

        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(gateway,
                McpEntrypointFixture.frame("""
                        {"jsonrpc":"2.0","id":"tools","method":"tools/list","params":{}}
                        """));

        JsonNode tools = McpEntrypointFixture.responses(invocation.stdout()).get(0).path("result").path("tools");

        assertThat(tools.get(0).path("name").textValue()).isEqualTo("first_tool");
        assertThat(tools.get(0).path("inputSchema").path("type").textValue()).isEqualTo("object");
        assertThat(tools.get(0).has("inputSchemaRef")).isFalse();
        assertThat(tools.get(1).path("name").textValue()).isEqualTo("second_tool");
        assertThat(tools.get(1).path("inputSchema").path("type").textValue()).isEqualTo("object");
        assertThat(tools.get(1).has("outputSchemaRef")).isFalse();
    }

    @Test
    void sequentialValidRequestsReturnResponsesInInputOrder() throws Exception {
        String frames = McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect"}}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"search","method":"tools/call","params":{"name":"search_artifacts","arguments":{"query":"order"}}}
                """);

        List<JsonNode> responses = McpEntrypointFixture.responses(
                McpEntrypointFixture.invoke(McpEntrypointFixture.gateway(), frames).stdout());

        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).path("id").textValue()).isEqualTo("status");
        assertThat(McpEntrypointFixture.toolCallContent(responses.get(0)).path("artifactGenerationId").textValue())
                .isEqualTo("artifacts-1");
        assertThat(responses.get(1).path("id").textValue()).isEqualTo("search");
        assertThat(McpEntrypointFixture.toolCallContent(responses.get(1)).path("summary").textValue())
                .isEqualTo("1 ranked result(s)");
    }

    @Test
    void malformedJsonUsesStdoutProtocolFrameAndLeavesStderrClean() throws Exception {
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(
                McpEntrypointFixture.gateway(), "Content-Length: 1\r\n\r\n{");

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);

        assertThat(McpEntrypointFixture.stderrWithoutShutdownDiagnostic(invocation.stderr())).isEmpty();
        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32700);
    }

    private static PluginToolDescriptor descriptor(String name) {
        return new PluginToolDescriptor(name, "Descriptor " + name,
                "mcp/tools/" + name + ".schema.json", "mcp/tools/" + name + ".schema.json",
                65_536, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", "");
    }
}
