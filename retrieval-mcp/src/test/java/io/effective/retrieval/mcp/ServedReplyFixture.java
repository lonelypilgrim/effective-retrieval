package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

/**
 * Feature 518 (plan D1) — serve one tool call through the REAL {@code tools/call} loop and return what a client
 * receives: the inner content text, its parse, and its restored form.
 *
 * <p>MADD deferral and MCP byte bounding happen inside {@code callTool}, after the gateway returns. 399's guard
 * calls the gateway directly, so a {@code deliveryPolicy=defer} request came back direct and no deferral branch
 * or cached-result handle was ever observable. Going through {@link McpServerMain#serve} closes that gap.
 */
final class ServedReplyFixture {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** One served reply: the bytes as sent, their parse, and the client-restored form (440's contract). */
    record Reply(String raw, JsonNode wire, JsonNode restored) {
    }

    private ServedReplyFixture() {
    }

    /** Serve on the shared indexed project (F1), serialized with every other conformance guard. */
    static Reply shared(String tool, Map<String, Object> arguments) throws Exception {
        SchemaConformanceFixture fixture = SchemaConformanceFixture.shared();
        synchronized (fixture) {
            return call(fixture.gateway(), tool, arguments);
        }
    }

    /** Serve on any gateway through the real serve loop. A JSON-RPC level error is a fixture defect, not a reply. */
    static Reply call(McpToolGateway gateway, String tool, Map<String, Object> arguments) throws Exception {
        String body = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", "served-reply-518", "method",
                "tools/call", "params", Map.of("name", tool, "arguments", arguments)));
        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(body));
        if (invocation.exitCode() != 0) {
            throw new IllegalStateException(tool + ": serve loop exited " + invocation.exitCode());
        }
        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).getFirst();
        if (response.has("error")) {
            throw new IllegalStateException(tool + ": JSON-RPC error " + response.get("error"));
        }
        String raw = response.path("result").path("content").get(0).path("text").textValue();
        if (raw == null) {
            throw new IllegalStateException(tool + ": no content text in " + response);
        }
        JsonNode wire = JSON.readTree(raw);
        return new Reply(raw, wire, OutputClosureReplyTest.restore(wire));
    }

    /** Feature 524: the served text of a non-JSON {@code responseFormat} reply, through the same serve loop. */
    static String callText(McpToolGateway gateway, String tool, Map<String, Object> arguments) throws Exception {
        String body = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", "served-reply-524", "method",
                "tools/call", "params", Map.of("name", tool, "arguments", arguments)));
        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(body));
        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).getFirst();
        String text = response.path("result").path("content").get(0).path("text").textValue();
        if (invocation.exitCode() != 0 || text == null) {
            throw new IllegalStateException(tool + ": no served text in " + response);
        }
        return text;
    }
}
