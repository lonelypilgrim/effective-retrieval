package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.testing.Sequential;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junitpioneer.jupiter.DefaultLocale;

import static org.assertj.core.api.Assertions.assertThat;

@Sequential // @DefaultLocale mutates JVM default locale
class ContractMcpDescriptorFieldsTest {
    @Test
    void descriptorsPreserveBoundedNavigationSchemaFields() {
        // Feature 177: assert over the Advanced tier (all 20 advertised tools + get_tool_docs).
        var descriptors = McpServerMain.gatewayForTier(true).descriptors();

        Map<String, Object> documentationRefs = descriptors.stream()
                .collect(Collectors.toMap(PluginToolDescriptor::name, PluginToolDescriptor::documentationRefs));
        // Feature 176/177: consolidated 20-tool documentationRefs + get_tool_docs.
        assertThat(documentationRefs).containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                Map.entry("assemble_fix_context", List.of("fix-context", "mcp-bounded-response")),
                Map.entry("assemble_related_context", List.of("related-context", "mcp-bounded-response")),
                Map.entry("assemble_review_context", List.of("review-context", "mcp-bounded-response")), // 212.
                Map.entry("check_facts", List.of("check-facts", "mcp-bounded-response")), // 321.
                Map.entry("describe_artifact_structure", List.of("artifact-structure", "mcp-bounded-response")),
                Map.entry("detect_smells", List.of("detect-smells", "mcp-bounded-response")), // Feature 236.
                Map.entry("explain_related", List.of("flow-explanation", "mcp-bounded-response")),
                Map.entry("explain_stack_trace", List.of("explain-stack-trace", "mcp-bounded-response")), // 193.
                Map.entry("find_unreferenced", List.of("find-unreferenced", "mcp-bounded-response")), // 191.
                Map.entry("get_architecture", List.of("architecture-overview", "mcp-bounded-response")),
                Map.entry("get_artifact", List.of("artifact-search", "mcp-bounded-response")),
                Map.entry("get_cluster_info", List.of("clustering-retrieval", "mcp-bounded-response")),
                Map.entry("get_code_fragment", List.of("artifact-search", "mcp-bounded-response")),
                Map.entry("get_plugin_info", List.of("mcp-plugin-metadata", "mcp-bounded-response")),
                Map.entry("get_test_coverage", List.of("test-coverage", "mcp-bounded-response")),
                Map.entry("get_tool_docs", List.of("mcp-entrypoint")), // Feature 177.
                Map.entry("impact", List.of("impact-analysis", "mcp-bounded-response")),
                Map.entry("manage_project_index", List.of("mcp-entrypoint")),
                Map.entry("manage_snapshot", List.of("mcp-entrypoint")),
                Map.entry("quality_report", List.of("mcp-quality", "mcp-bounded-response")),
                Map.entry("query_graph", List.of("mcp-entrypoint")), // Feature 204.
                Map.entry("read_cached_result", List.of("mcp-entrypoint")), // Feature 179.
                Map.entry("recommend_tests", List.of("recommend-tests", "mcp-bounded-response")),
                Map.entry("resolve_symbol", List.of("artifact-search", "mcp-bounded-response")), // Feature 292.
                Map.entry("search_artifacts", List.of("artifact-search", "mcp-bounded-response")),
                Map.entry("search_source", List.of("source-content-search", "mcp-bounded-response")),
                Map.entry("structural_search", List.of("artifact-search", "mcp-bounded-response")), // Feature 272.
                Map.entry("trace_boundary_flow", List.of("trace-navigation", "mcp-bounded-response")),
                Map.entry("traverse", List.of("mcp-entrypoint")),
                Map.entry("validate_refactoring", List.of("validate-refactoring", "mcp-bounded-response"))));
        assertThat(descriptors).allSatisfy(descriptor -> {
            assertThat(descriptor.inputSchemaRef()).as(descriptor.name()).isEqualTo(
                    "mcp/tools/" + descriptor.name() + ".schema.json");
            assertThat(descriptor.outputSchemaRef()).as(descriptor.name()).isEqualTo(
                    "mcp/tools/" + descriptor.name() + ".schema.json");
            int expectedMaxResponseSize = (descriptor.name().equals("manage_project_index")
                    || descriptor.name().equals("manage_snapshot")
                    || descriptor.name().equals("search_source")
                    || descriptor.name().equals("get_architecture")
                    || descriptor.name().equals("get_test_coverage")
                    || descriptor.name().equals("assemble_fix_context")
                    || descriptor.name().equals("assemble_related_context") // Feature 180.
                    || descriptor.name().equals("assemble_review_context") // Feature 212.
                    || descriptor.name().equals("get_code_fragment")
                    || descriptor.name().equals("validate_refactoring")
                    || descriptor.name().equals("recommend_tests")
                    || descriptor.name().equals("get_tool_docs") // Feature 177.
                    || descriptor.name().equals("read_cached_result") // Feature 179.
                    || descriptor.name().equals("find_unreferenced") // Feature 191 (FR-013 pin).
                    ) ? 262_144 : 65_536;  // Feature 152
            assertThat(descriptor.maxResponseSize())
                    .as("maxResponseSize for " + descriptor.name())
                    .isEqualTo(expectedMaxResponseSize);
        });
        Map<String, String> cliStatuses = descriptors.stream()
                .collect(Collectors.toMap(PluginToolDescriptor::name, PluginToolDescriptor::cliEquivalentStatus));
        // Feature 176: get_plugin_info + quality_report stay MCP_ONLY.
        assertThat(cliStatuses).containsEntry("get_plugin_info", "MCP_ONLY")
                .containsEntry("quality_report", "MCP_ONLY")
                .containsEntry("read_cached_result", "MCP_ONLY") // Feature 179 (FR-029).
                .containsEntry("query_graph", "MCP_ONLY"); // Feature 204 (FR-018).
        assertThat(cliStatuses.entrySet().stream()
                .filter(entry -> !Set.of("get_plugin_info", "quality_report", "read_cached_result",
                        "query_graph")
                        .contains(entry.getKey()))
                .map(Map.Entry::getValue)
                .collect(Collectors.toSet()))
                .containsExactly("SUPPORTED");
        assertThat(descriptors.stream()
                .filter(descriptor -> "MCP_ONLY".equals(descriptor.cliEquivalentStatus()))
                .map(PluginToolDescriptor::mcpOnlyReason))
                .allSatisfy(reason -> assertThat(reason).contains("No CLI equivalent"));
    }

    @Test
    void descriptorNamesStayCanonicalAndUnique() {
        // Feature 177: the full canonical surface lives in the Advanced tier (20 + get_tool_docs = 21).
        var names = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toList());

        assertThat(names).containsExactlyInAnyOrder(
                "assemble_fix_context",
                "assemble_related_context", // Feature 180.
                "assemble_review_context", // Feature 212.
                "check_facts", // Feature 321.
                "describe_artifact_structure",
                "detect_smells", // Feature 236.
                "explain_related",
                "explain_stack_trace", // Feature 193.
                "find_unreferenced", // Feature 191.
                "get_architecture",
                "get_artifact",
                "get_cluster_info", // Feature 176.
                "get_code_fragment",
                "get_plugin_info", // Feature 176.
                "get_test_coverage",
                "get_tool_docs", // Feature 177.
                "impact",
                "manage_project_index", // Feature 176.
                "manage_snapshot", // Feature 176.
                "quality_report",
                "query_graph", // Feature 204.
                "read_cached_result", // Feature 179.
                "recommend_tests",
                "resolve_symbol", // Feature 292.
                "search_artifacts",
                "search_source",
                "structural_search", // Feature 272.
                "trace_boundary_flow", // Feature 176.
                "traverse", // absorbs trace_path.
                "validate_refactoring");
        assertThat(names).doesNotHaveDuplicates();
        assertThat(names).allMatch(name -> name.equals(name.toLowerCase(Locale.ROOT)) && !name.contains("-"));
    }

    /**
     * Feature 208 (FR-008, AC3.2) — PAIRED determinism regression-pin: every advertised tool name
     * folds byte-identically under a forced Turkish default locale and a forced English default
     * locale, and each fold equals the name (the all-lowercase, host-locale-independent tool-name
     * contract). This pins locale-independence so a future non-ASCII name cannot silently diverge;
     * it is NOT a failure-without-fix claim (the present names are ASCII).
     */
    @Test
    @DefaultLocale("tr")
    void toolNamesFoldLocaleIndependentlyUnderTurkishDefaultLocale() {
        assertToolNamesFoldLocaleIndependently();
    }

    @Test
    @DefaultLocale("en")
    void toolNamesFoldLocaleIndependentlyUnderEnglishDefaultLocale() {
        assertToolNamesFoldLocaleIndependently();
    }

    private void assertToolNamesFoldLocaleIndependently() {
        List<String> names = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toList());
        assertThat(names).isNotEmpty();
        for (String name : names) {
            assertThat(name.toLowerCase(Locale.ROOT))
                    .isEqualTo(name.toLowerCase(Locale.ENGLISH))
                    .isEqualTo(name);
        }
    }

    @Test
    void indexSchemasExposeDiagnosticSummaries() throws Exception {
        // Feature 176: manage_project_index inherits index_status' diagnosticSummaries output shape.
        assertSchemaContainsDiagnosticSummary("mcp/tools/manage_project_index.schema.json");
    }

    private void assertSchemaContainsDiagnosticSummary(String resource) throws Exception {
        String schema = new String(Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(resource).readAllBytes(), StandardCharsets.UTF_8);

        assertThat(schema).contains("\"diagnosticSummaries\"");
        assertThat(schema).contains("\"sampledCount\"");
        assertThat(schema).contains("\"omittedCount\"");
        assertThat(schema).contains("\"totalCount\"");
    }
}
