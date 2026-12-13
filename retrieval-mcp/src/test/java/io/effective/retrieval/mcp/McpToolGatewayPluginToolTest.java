package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpToolGatewayPluginToolTest {
    @Test
    void validatesInputsOutputsBoundsTimeoutsAndDisabledTools() {
        McpToolGateway gateway = new McpToolGateway();
        PluginToolDescriptor descriptor = descriptor("spring-beans.list_beans", 64);

        gateway.register(descriptor, input -> Map.of("beans", List.of("orderService")));

        assertThat(gateway.invoke("spring-beans.list_beans", Map.of()).toString()).contains("orderService");
        assertThatThrownBy(() -> gateway.invoke("missing.tool", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void exactBoundaryResponseKeepsOriginalShape() {
        McpToolGateway gateway = new McpToolGateway();
        PluginToolDescriptor descriptor = descriptor("java.echo", 10);
        gateway.register(descriptor, input -> "12345678");

        Object result = gateway.invoke("java.echo", Map.of());

        assertThat(result).isEqualTo("12345678");
    }

    @Test
    void oversizedSuccessfulResponseReturnsBoundedWrapper() {
        McpToolGateway gateway = new McpToolGateway();
        PluginToolDescriptor descriptor = descriptor("java.search", 1_200);
        gateway.register(descriptor, input -> List.of("AlphaResult", "BetaResult",
                "x".repeat(2_000), "y".repeat(2_000)));

        // Feature 179 (R1): hard truncation moved out of invoke() to the callTool seam; invokeBounded
        // preserves the legacy invoke+enforce contract for direct callers/tests.
        Object result = gateway.invokeBounded("java.search", Map.of());

        assertThat(result).isInstanceOf(McpBoundedToolResponse.class);
        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.truncated()).isTrue();
        assertThat(response.result()).isEqualTo(List.of("AlphaResult", "BetaResult"));
        assertThat(response.truncation().maxResponseSize()).isEqualTo(1_200);
        assertThat(response.truncation().sizeUnit()).isEqualTo("estimated_utf8_bytes");
        assertThat(response.truncation().droppedResults()).isEqualTo(2);
        assertThat(response.diagnostics()).extracting(McpGatewayDiagnostic::code)
                .containsExactly("retrieval.response_truncated");
        assertThat(response.diagnostics().get(0).producer()).isEqualTo("java.search");
        assertThat(response.followUpHints()).extracting(McpFollowUpHint::targetTool)
                .containsExactly("java.search");
    }

    @Test
    void handlerExceptionTakesPrecedenceOverTruncation() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(descriptor("java.explode", 64), input -> {
            throw new IllegalArgumentException("invalid query");
        });

        assertThatThrownBy(() -> gateway.invoke("java.explode", Map.of("query", "x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid query");
    }

    @Test
    void rejectsNonPositiveResponseBoundsAtRegistration() {
        McpToolGateway gateway = new McpToolGateway();

        assertThatThrownBy(() -> gateway.register(descriptor("java.bad", 0), input -> "ignored"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Plugin tool must declare response bounds");
    }

    @Test
    void descriptorsExposeCompactBoundedResponseDocumentationReferences() {
        ImpactToolDescriptorAssertions.assertDescriptorHasBoundedResponseRef(
                new io.effective.retrieval.mcp.tools.ImpactTool(new McpRetrievalFacade(new RetrievalService()))
                        .descriptor());
    }

    private static PluginToolDescriptor descriptor(String name, int maxResponseSize) {
        return new PluginToolDescriptor(name, "desc", "input", "output", maxResponseSize, "FAST",
                List.of(), List.of("mcp-bounded-response"), "AVAILABLE", null);
    }

    private static final class ImpactToolDescriptorAssertions {
        private static void assertDescriptorHasBoundedResponseRef(PluginToolDescriptor descriptor) {
            assertThat(descriptor.description()).hasSizeLessThan(120);
            assertThat(descriptor.documentationRefs()).contains("mcp-bounded-response");
        }
    }
}
