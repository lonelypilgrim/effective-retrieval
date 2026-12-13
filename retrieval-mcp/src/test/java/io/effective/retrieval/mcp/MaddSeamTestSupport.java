package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.madd.MaddConfig;
import io.effective.retrieval.mcp.madd.MaddContext;
import io.effective.retrieval.mcp.madd.McpResultCache;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Feature 179 test support: builds a gateway with an installed MADD context (controllable clock and
 * fixed generation/binding) and registered fixture handlers, then drives the REAL callTool seam via
 * {@link McpEntrypointFixture#invoke}.
 */
final class MaddSeamTestSupport {

    final McpToolGateway gateway = new McpToolGateway();
    final AtomicLong clock = new AtomicLong(1_000L);
    final McpResultCache cache;
    final MaddContext context;
    String artifactGen = "artifacts-1";
    String graphGen = "graph-1";
    String binding = "/proj";

    MaddSeamTestSupport(MaddConfig config) {
        this.cache = new McpResultCache(config, clock::get);
        this.context = new MaddContext(cache, config,
                () -> artifactGen, () -> graphGen, () -> binding);
        gateway.installMadd(context);
        io.effective.retrieval.mcp.tools.ReadCachedResultTool readTool =
                new io.effective.retrieval.mcp.tools.ReadCachedResultTool(context, gateway.truncator());
        gateway.register(readTool.descriptor(), readTool::handle);
    }

    MaddSeamTestSupport() {
        this(new MaddConfig(32_768, 64, 32L * 1024 * 1024, 300_000, 900_000, true));
    }

    void register(String name, int maxResponseSize, Function<Map<String, Object>, Object> handler) {
        gateway.register(descriptor(name, maxResponseSize), handler);
    }

    static PluginToolDescriptor descriptor(String name, int maxResponseSize) {
        return new PluginToolDescriptor(name, "fixture " + name,
                "mcp/tools/" + name + ".schema.json", "mcp/tools/" + name + ".schema.json",
                maxResponseSize, "FAST", java.util.List.of(), java.util.List.of("mcp-entrypoint"),
                "SUPPORTED", "");
    }

    /** Calls a tool through the serve loop and returns the parsed inner tool-result payload. */
    JsonNode call(String toolName, Map<String, Object> args) throws Exception {
        String argsJson = McpEntrypointFixture.JSON.writeValueAsString(args);
        String body = "{\"jsonrpc\":\"2.0\",\"id\":\"c\",\"method\":\"tools/call\",\"params\":{"
                + "\"name\":\"" + toolName + "\",\"arguments\":" + argsJson + "}}";
        String frame = McpEntrypointFixture.frame(body);
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(gateway, frame);
        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);
        return McpEntrypointFixture.toolCallContent(response);
    }

    /** The exact inner-text bytes the server emitted for a tool call (post-MADD, post-wrap). */
    String callText(String toolName, Map<String, Object> args) throws Exception {
        String argsJson = McpEntrypointFixture.JSON.writeValueAsString(args);
        String body = "{\"jsonrpc\":\"2.0\",\"id\":\"c\",\"method\":\"tools/call\",\"params\":{"
                + "\"name\":\"" + toolName + "\",\"arguments\":" + argsJson + "}}";
        String frame = McpEntrypointFixture.frame(body);
        McpEntrypointFixture.Invocation invocation = McpEntrypointFixture.invoke(gateway, frame);
        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);
        return response.path("result").path("content").path(0).path("text").asText();
    }
}
