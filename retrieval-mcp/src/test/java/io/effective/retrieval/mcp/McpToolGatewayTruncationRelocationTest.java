package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** R1 (FR-005): truncation moved OUT of invoke; invoke returns raw; descriptorFor + invokeBounded exist. */
class McpToolGatewayTruncationRelocationTest {

    private static PluginToolDescriptor descriptor(String name, int max) {
        return new PluginToolDescriptor(name, "fixture", "mcp/tools/" + name + ".schema.json",
                "mcp/tools/" + name + ".schema.json", max, "FAST", List.of(),
                List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    @Test
    void invokeReturnsRawHandlerResultWithoutTruncation() {
        McpToolGateway gateway = new McpToolGateway();
        List<String> big = List.of("a".repeat(2_000), "b".repeat(2_000), "c".repeat(2_000));
        gateway.register(descriptor("search_artifacts", 1_200), in -> big);
        // invoke no longer truncates: it returns the raw oversized list.
        Object raw = gateway.invoke("search_artifacts", Map.of());
        assertThat(raw).isEqualTo(big);
        assertThat(raw).isNotInstanceOf(McpBoundedToolResponse.class);
    }

    @Test
    void invokeBoundedPreservesLegacyTruncationContract() {
        McpToolGateway gateway = new McpToolGateway();
        List<String> big = List.of("a".repeat(2_000), "b".repeat(2_000), "c".repeat(2_000));
        gateway.register(descriptor("search_artifacts", 1_200), in -> big);
        Object bounded = gateway.invokeBounded("search_artifacts", Map.of());
        assertThat(bounded).isInstanceOf(McpBoundedToolResponse.class);
        assertThat(((McpBoundedToolResponse) bounded).truncated()).isTrue();
    }

    @Test
    void descriptorForReturnsTheKeyedDescriptor() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(descriptor("impact", 65_536), in -> Map.of("ok", true));
        assertThat(gateway.descriptorFor("impact")).isPresent();
        assertThat(gateway.descriptorFor("impact").get().maxResponseSize()).isEqualTo(65_536);
        assertThat(gateway.descriptorFor("missing")).isEmpty();
    }

    @Test
    void mcpBoundedResponsePassesThroughTruncatorUnchanged() {
        McpToolGateway gateway = new McpToolGateway();
        // A handler returning an already-bounded response is passed through invokeBounded unchanged.
        McpTruncationMetadata meta = new McpTruncationMetadata(100, 200, 50, "estimated_utf8_bytes",
                "response_too_large", 1);
        McpBoundedToolResponse pre = McpBoundedToolResponse.truncated(
                Map.of("x", 1), "pre-bounded", meta, List.of(), List.of());
        gateway.register(descriptor("impact", 65_536), in -> pre);
        assertThat(gateway.invokeBounded("impact", Map.of())).isSameAs(pre);
    }
}
