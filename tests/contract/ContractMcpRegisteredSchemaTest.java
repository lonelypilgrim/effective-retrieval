package contract;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContractMcpRegisteredSchemaTest {
    @Test
    void everyRegisteredCoreToolHasCanonicalSchemaResource() {
        var snapshot = ContractSnapshotSupport.registeredMcpToolDescriptors().stream()
                .map(this::descriptorContract)
                .toList();

        ContractSnapshotSupport.assertSnapshot("registered MCP schemas", """
                [
                  {
                    maxResponseSize: 262144,
                    name: "assemble_fix_context",
                    schemaRef: "mcp/tools/assemble_fix_context.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "assemble_related_context",
                    schemaRef: "mcp/tools/assemble_related_context.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "assemble_review_context",
                    schemaRef: "mcp/tools/assemble_review_context.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "check_facts",
                    schemaRef: "mcp/tools/check_facts.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "describe_artifact_structure",
                    schemaRef: "mcp/tools/describe_artifact_structure.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "detect_smells",
                    schemaRef: "mcp/tools/detect_smells.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "explain_related",
                    schemaRef: "mcp/tools/explain_related.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "explain_stack_trace",
                    schemaRef: "mcp/tools/explain_stack_trace.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "find_unreferenced",
                    schemaRef: "mcp/tools/find_unreferenced.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "get_architecture",
                    schemaRef: "mcp/tools/get_architecture.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "get_artifact",
                    schemaRef: "mcp/tools/get_artifact.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "get_cluster_info",
                    schemaRef: "mcp/tools/get_cluster_info.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "get_code_fragment",
                    schemaRef: "mcp/tools/get_code_fragment.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "get_plugin_info",
                    schemaRef: "mcp/tools/get_plugin_info.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "get_test_coverage",
                    schemaRef: "mcp/tools/get_test_coverage.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "get_tool_docs",
                    schemaRef: "mcp/tools/get_tool_docs.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "impact",
                    schemaRef: "mcp/tools/impact.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "manage_project_index",
                    schemaRef: "mcp/tools/manage_project_index.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "manage_snapshot",
                    schemaRef: "mcp/tools/manage_snapshot.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "quality_report",
                    schemaRef: "mcp/tools/quality_report.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "query_graph",
                    schemaRef: "mcp/tools/query_graph.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "read_cached_result",
                    schemaRef: "mcp/tools/read_cached_result.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "recommend_tests",
                    schemaRef: "mcp/tools/recommend_tests.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "resolve_symbol",
                    schemaRef: "mcp/tools/resolve_symbol.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "search_artifacts",
                    schemaRef: "mcp/tools/search_artifacts.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "search_source",
                    schemaRef: "mcp/tools/search_source.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "structural_search",
                    schemaRef: "mcp/tools/structural_search.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "trace_boundary_flow",
                    schemaRef: "mcp/tools/trace_boundary_flow.schema.json"
                  },
                  {
                    maxResponseSize: 65536,
                    name: "traverse",
                    schemaRef: "mcp/tools/traverse.schema.json"
                  },
                  {
                    maxResponseSize: 262144,
                    name: "validate_refactoring",
                    schemaRef: "mcp/tools/validate_refactoring.schema.json"
                  }
                ]
                """, snapshot);

        for (PluginToolDescriptor descriptor : ContractSnapshotSupport.registeredMcpToolDescriptors()) {
            String schemaFile = descriptor.name() + ".schema.json";
            assertThat(ContractSnapshotSupport.schemaResourceNames())
                    .as("schema resource for " + descriptor.name())
                    .contains(schemaFile);
            assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/" + schemaFile);
            assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/" + schemaFile);
        }
    }

    private Map<String, Object> descriptorContract(PluginToolDescriptor descriptor) {
        return ContractSnapshotSupport.orderedMap(
                "name", descriptor.name(),
                "schemaRef", descriptor.inputSchemaRef(),
                "maxResponseSize", descriptor.maxResponseSize());
    }
}
