package io.effective.retrieval.mcp;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpToolGatewayEntrypointContractTest {
    @Test
    void exposesRegisteredDescriptorsForEntrypointToolListing() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(McpEntrypointFixture.descriptor("search_artifacts", "mcp/tools/search_artifacts.schema.json"),
                input -> Map.of());

        assertThat(gateway.descriptors()).extracting("name").containsExactly("search_artifacts");
        assertThat(gateway.descriptors().get(0).inputSchemaRef()).isEqualTo("mcp/tools/search_artifacts.schema.json");
    }
}
