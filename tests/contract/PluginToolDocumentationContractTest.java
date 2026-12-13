package contract;

import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginToolDocumentationContractTest {

    @Test
    void getArchitectureToolDocumentsItsPurposeInputAndOutput() {
        // Feature 111 (FR-015, TQ-007): the get_architecture tool's descriptor documents the deterministic,
        // bounded one-call orientation (purpose), the optional project-root input, and the bounded output
        // sections (totals + capped lists + the not-indexed status). Agents read this to choose the tool.
        var descriptor = new GetArchitectureTool().descriptor();
        assertThat(descriptor.name()).isEqualTo("get_architecture");
        // Feature 177 (FIX 1): the rich purpose/output/bounded-contract prose moved from the slim served
        // description to the lossless MANUAL (recoverable via get_tool_docs); the served description is now
        // a one-sentence form. The documentation contract is asserted on the MANUAL.
        assertThat(GetArchitectureTool.MANUAL)
                // purpose
                .contains("Deterministic", "one-call architecture orientation")
                // output sections (what the agent gets back)
                .contains("totals", "entrypoint anchors", "persistence anchors", "tests summary",
                        "uncertainty summary")
                // bounded contract (no full dump)
                .contains("capped", "NO full-graph dump")
                // follow-up handles (input to the next tools) + the not-indexed status
                .contains("get_artifact", "architecture.not_indexed");
    }

    @Test
    void pluginDocsDescribeAgentRelevantToolBehavior() {
        String docs = new PluginMetadataTools().getPluginDocs("spring-beans", "overview");

        assertThat(docs)
                .contains("Spring beans retrieval model")
                .contains("beans")
                .contains("injects");
        assertThat(new PluginMetadataTools().getPluginDocs("jpa-hibernate", "route-to-table-hibernate"))
                .contains("canonical qualified db.table IDs")
                .contains("schema/catalog values are identity components")
                .doesNotContain("schema-qualified table identity is deferred");
        assertThat(new PluginMetadataTools().getPluginDocs("mybatis", "route-to-table-mybatis"))
                .contains("XML and annotated mapper statements")
                .contains("JSqlParser supplies directional references")
                .contains("heuristic fallback on verified SQL spans")
                .contains("coverage, conditions, and source evidence");
        assertThat(new PluginMetadataTools().getPluginDocs("sql-schema", "overview"))
                .contains("line-aware DDL evidence")
                .contains("sql.parse_failure/sql.reduced_precision");
    }
}
