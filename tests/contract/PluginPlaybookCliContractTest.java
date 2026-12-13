package contract;

import io.effective.retrieval.cli.commands.PluginCommands;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginPlaybookCliContractTest {
    @Test
    void cliPluginDocsCommandCarriesExplicitPlaybookSectionRequest() {
        PluginCommands.GetPluginDocs command = new PluginCommands.GetPluginDocs("java-source", "route-to-table-java");

        assertThat(command.pluginId()).isEqualTo("java-source");
        assertThat(command.sectionId()).isEqualTo("route-to-table-java");
        assertThat(command.includeDetailedPlaybook()).isTrue();
    }
}
