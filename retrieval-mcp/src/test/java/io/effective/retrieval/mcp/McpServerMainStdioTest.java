package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpServerMainStdioTest {
    @Test
    void handlesInitializeAndListToolsWithJsonLineMessages() throws Exception {
        String messages = McpEntrypointFixture.line("""
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}
                """) + McpEntrypointFixture.line("""
                {"jsonrpc":"2.0","method":"notifications/initialized","params":{}}
                """) + McpEntrypointFixture.line("""
                {"jsonrpc":"2.0","id":"tools","method":"tools/list","params":{}}
                """);

        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(McpEntrypointFixture.gateway(), messages);

        assertThat(invocation.exitCode()).isZero();
        assertThat(McpEntrypointFixture.stderrWithoutShutdownDiagnostic(invocation.stderr())).isEmpty();
        assertThat(invocation.stdout()).doesNotContain("Content-Length");
        List<JsonNode> responses = McpEntrypointFixture.lineResponses(invocation.stdout());
        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).path("id").intValue()).isEqualTo(1);
        assertThat(responses.get(0).path("result").path("capabilities").path("tools").path("listChanged").booleanValue())
                .isFalse();
        assertThat(responses.get(1).path("id").textValue()).isEqualTo("tools");
        assertThat(responses.get(1).path("result").path("tools").get(0).path("name").textValue())
                .isEqualTo("search_artifacts");
        assertThat(responses.get(1).path("result").path("tools").get(0).path("inputSchema").isObject())
                .isTrue();
    }

    @Test
    void handlesInitializeAndListToolsWithContentLengthFrames() throws Exception {
        String frames = McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","method":"notifications/initialized","params":{}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"tools","method":"tools/list","params":{}}
                """);

        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(McpEntrypointFixture.gateway(), frames);

        assertThat(invocation.exitCode()).isZero();
        assertThat(McpEntrypointFixture.stderrWithoutShutdownDiagnostic(invocation.stderr())).isEmpty();
        List<JsonNode> responses = McpEntrypointFixture.responses(invocation.stdout());
        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).path("id").intValue()).isEqualTo(1);
        assertThat(responses.get(0).path("result").path("capabilities").path("tools").path("listChanged").booleanValue())
                .isFalse();
        assertThat(responses.get(1).path("id").textValue()).isEqualTo("tools");
        assertThat(responses.get(1).path("result").path("tools").get(0).path("name").textValue())
                .isEqualTo("search_artifacts");
        assertThat(responses.get(1).path("result").path("tools").get(0).path("inputSchema").isObject())
                .isTrue();
        assertThat(responses.get(1).path("result").path("tools").get(0).has("inputSchemaRef"))
                .isFalse();
    }

    @Test
    void routesCallToolThroughGatewayAndPreservesBoundedFields() throws Exception {
        String frames = McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"call-1","method":"tools/call","params":{"name":"search_artifacts","arguments":{"query":"order"}}}
                """);

        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(McpEntrypointFixture.gateway(), frames);

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);
        JsonNode result = McpEntrypointFixture.toolCallContent(response);
        assertThat(result.path("summary").textValue()).isEqualTo("1 ranked result(s)");
        assertThat(result.path("data").get(0).path("id").textValue()).isEqualTo("java.class:OrderService"); // 130: artifactId removed (==id)
        assertThat(result.path("responseConfidence").path("highest").textValue()).isEqualTo("EXACT");
        assertThat(result.path("continuation").path("cursor").textValue()).isEqualTo("next");
        assertThat(result.path("truncated").booleanValue()).isFalse();
    }

    @Test
    void mapsJsonRpcErrorsAndContinuesWithLaterRequestsInOrder() throws Exception {
        McpToolGateway gateway = McpEntrypointFixture.gateway();
        gateway.register(McpEntrypointFixture.descriptor("explode", "mcp/tools/explode.schema.json"), input -> {
            throw new IllegalStateException("boom");
        });
        String frames = McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"bad-method","method":"missing","params":{}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"bad-tool","method":"tools/call","params":{"name":"missing","arguments":{}}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"explode","method":"tools/call","params":{"name":"explode","arguments":{}}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect"}}}
                """);

        List<JsonNode> responses = McpEntrypointFixture.responses(McpEntrypointFixture.invoke(gateway, frames).stdout());

        assertThat(responses).hasSize(4);
        assertThat(responses.get(0).path("id").textValue()).isEqualTo("bad-method");
        assertThat(responses.get(0).path("error").path("code").intValue()).isEqualTo(-32601);
        assertThat(responses.get(1).path("id").textValue()).isEqualTo("bad-tool");
        assertThat(responses.get(1).path("error").path("code").intValue()).isEqualTo(-32602);
        assertThat(responses.get(2).path("id").textValue()).isEqualTo("explode");
        assertThat(responses.get(2).path("error").path("code").intValue()).isEqualTo(-32603);
        assertThat(responses.get(3).path("id").textValue()).isEqualTo("status");
        assertThat(McpEntrypointFixture.toolCallContent(responses.get(3)).path("artifactGenerationId").textValue())
                .isEqualTo("artifacts-1");
    }

    @Test
    void rejectsMalformedOrOversizedFramesBeforeToolExecution() throws Exception {
        McpToolGateway gateway = McpEntrypointFixture.gateway();

        McpEntrypointFixture.Invocation malformed = McpEntrypointFixture.invoke(gateway,
                "Content-Length: 7\r\n\r\nnot-json");
        McpEntrypointFixture.Invocation oversized = McpEntrypointFixture.invoke(gateway,
                "Content-Length: 1048577\r\n\r\n{}");

        assertThat(McpEntrypointFixture.responses(malformed.stdout()).get(0).path("error").path("code").intValue())
                .isEqualTo(-32700);
        assertThat(McpEntrypointFixture.responses(oversized.stdout()).get(0).path("error").path("code").intValue())
                .isEqualTo(-32700);
    }
}
