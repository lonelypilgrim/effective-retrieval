package contract;

import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginPlaybookMcpContractTest {
    @Test
    void mcpPluginDocsExposeBoundedPlaybookSummaryAndExplicitDetails() {
        PluginMetadataTools tools = new PluginMetadataTools();

        assertThat(tools.getPluginDocs("java-source", "playbooks"))
                .isEqualTo("route-to-table-java: Java handler to persistence (workflow.route_to_table)");
        assertThat(tools.getPluginDocs("java-source", "route-to-table-java"))
                .contains("Evidence:", "Diagnostics:")
                .hasSizeLessThanOrEqualTo(2048);
    }
}
