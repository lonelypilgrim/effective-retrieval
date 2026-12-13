package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.workflow.PluginPlaybook;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginDocumentationCatalogPlaybookTest {
    @Test
    void playbookSummariesAreBoundedAndDetailedSectionsRequireExplicitRequest() {
        PluginPlaybook playbook = new PluginPlaybook("route-to-table", "workflow.route_to_table",
                "Route to table", "route-to-table-doc", List.of("java.source-model"),
                Map.of("required", List.of("source_path", "line_range")), List.of("retrieval.bm25_false_positive_risk"),
                Map.of("defaultMaxResponseSize", 32768));
        PluginDocumentationCatalog catalog = new PluginDocumentationCatalog();

        assertThat(catalog.playbookSummaries(List.of(playbook), 80)).containsExactly(
                "route-to-table: Route to table (workflow.route_to_table)");
        assertThat(catalog.playbookSection(playbook, false)).doesNotContain("Evidence:");
        assertThat(catalog.playbookSection(playbook, true)).contains(
                "Evidence: {required=[source_path, line_range]}",
                "Diagnostics: [retrieval.bm25_false_positive_risk]");
    }
}
