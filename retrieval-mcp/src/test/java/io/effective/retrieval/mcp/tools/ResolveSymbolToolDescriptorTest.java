package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.McpServerMain;
import org.junit.jupiter.api.Test;

/** Feature 292 (T030, FR-014) — MCP descriptor and Core registration. */
class ResolveSymbolToolDescriptorTest {

    @Test
    void descriptorIsCoreTierWithSchemaAndAllowedKeys() {
        PluginToolDescriptor descriptor = new ResolveSymbolTool().descriptor();
        assertThat(descriptor.name()).isEqualTo("resolve_symbol");
        assertThat(descriptor.maxResponseSize()).isEqualTo(65_536);
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/resolve_symbol.schema.json");
        var core = McpServerMain.gatewayForTier(false).descriptors().stream()
                .map(PluginToolDescriptor::name).toList();
        assertThat(core).contains("resolve_symbol");
    }
}
