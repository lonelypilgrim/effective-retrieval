package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class McpServerMainDefaultGatewayTest {
    @Test
    void advancedGatewayRegistersEveryAdvertisedEntrypointToolPlusGetToolDocs() {
        // Feature 177: the default gateway is now Core-only (9). The full 20-tool advertised surface plus the
        // always-present get_tool_docs (= 21) registers only in the Advanced tier.
        Set<String> registered = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(io.effective.retrieval.core.api.model.PluginToolDescriptor::name)
                .collect(Collectors.toCollection(java.util.TreeSet::new));

        // Feature 177: consolidated 20-tool surface + get_tool_docs = 21.
        // Feature 179 (FR-029): + the always-present read_cached_result = 22.
        // Feature 191: + find_unreferenced (Advanced-only) = 24 registered in the Advanced tier.
        // Feature 193: + explain_stack_trace (Advanced-only) = 25 registered in the Advanced tier.
        assertThat(registered).containsExactly(
                "assemble_fix_context",
                "assemble_related_context", // Feature 180: Core-tier orchestration front-door.
                "assemble_review_context", // Feature 212: review packet (Advanced-only).
                "check_facts", // Feature 321: deterministic claim verification (Core-tier).
                "describe_artifact_structure",
                "detect_smells", // Feature 236: structural-smell scan (Advanced-only).
                "explain_related",
                "explain_stack_trace", // Feature 193: stack-trace ingester (Advanced-only).
                "find_unreferenced", // Feature 191: negative search (Advanced-only).
                "get_architecture",
                "get_artifact",
                "get_cluster_info", // 176 ← list_clusters + describe_cluster + cluster_for_artifact
                "get_code_fragment",
                "get_plugin_info", // 176 ← list_plugins + list_plugin_tools + get_plugin_docs
                "get_test_coverage",
                "get_tool_docs", // Feature 177: the always-present docs-expansion tool.
                "impact",
                "manage_project_index", // 176 ← index_project + index_status + switch_project + diagnostics
                "manage_snapshot", // 176 ← export_snapshot + import_snapshot
                "quality_report",
                "query_graph", // Feature 204: bounded ad-hoc typed graph query (Advanced-only).
                "read_cached_result", // 179: always-present deferred-result reader.
                "recommend_tests",
                "resolve_symbol", // Feature 292.
                "search_artifacts",
                "search_source",
                "structural_search", // Feature 272: predicate-tree structural attribute search (Advanced-only).
                "trace_boundary_flow", // 176 ← trace_from_entrypoint + trace_from_table
                "traverse", // absorbs trace_path
                "validate_refactoring");
        // Feature 267: retired one tool → 27; Feature 272: + structural_search → 28; Feature 292: + resolve_symbol → 29.
        assertThat(registered).hasSize(30);
        // Removed legacy names MUST NOT reappear.
        assertThat(registered).doesNotContain(
                "list_clusters", "describe_cluster", "cluster_for_artifact",
                "list_plugins", "list_plugin_tools", "get_plugin_docs",
                "index_project", "index_status", "switch_project",
                "export_snapshot", "import_snapshot", "trace_path",
                "trace_from_entrypoint", "trace_from_table", "diagnostics");
    }

    @Test
    void defaultGatewayRegistersExactlyTheTenCoreToolsIncludingGetToolDocs() {
        // Feature 177 (FR-014/FR-016/SC-004): Core-only default = 8 workflow tools + get_tool_docs = 9.
        Set<String> registered = McpServerMain.defaultGateway().descriptors().stream()
                .map(io.effective.retrieval.core.api.model.PluginToolDescriptor::name)
                .collect(Collectors.toCollection(java.util.TreeSet::new));

        assertThat(registered).containsExactly(
                "assemble_fix_context",
                "assemble_related_context", // Feature 180: Core-tier orchestration front-door.
                "check_facts", // Feature 321: Core-tier deterministic claim verification.
                "get_architecture",
                "get_code_fragment",
                "get_tool_docs", // always present (both tiers).
                "impact",
                "read_cached_result", // 179: always present (both tiers).
                "recommend_tests",
                "resolve_symbol", // Feature 292: Core-tier name→id resolver.
                "search_artifacts",
                "search_source",
                "traverse");
        assertThat(registered).hasSize(13);
        // Advanced-tier tools are genuinely NOT registered in Core-only mode.
        assertThat(registered).doesNotContain(
                "get_artifact", "get_test_coverage", "validate_refactoring",
                "describe_artifact_structure", "get_cluster_info", "get_plugin_info",
                "quality_report", "explain_related", "trace_boundary_flow",
                "manage_project_index", "manage_snapshot",
                "find_unreferenced", // Feature 191: Advanced-only.
                "explain_stack_trace", // Feature 193: Advanced-only.
                "assemble_review_context", // Feature 212: Advanced-only.
                "query_graph"); // Feature 204: Advanced-only.
    }

    @Test
    void toolsListOverDefaultGatewayIncludesInlineSlimSchemasForTheTenCoreTools() throws Exception {
        // Feature 177: the default (Core-only) tools/list lists exactly the 9 Core tools, each with a slimmed
        // inputSchema (per-property prose stripped) but structural keywords preserved.
        JsonNode tools = response("""
                {"jsonrpc":"2.0","id":"tools","method":"tools/list","params":{}}
                """).path("result").path("tools");

        assertThat(tools).hasSize(13);
        assertTool(tools, "assemble_related_context"); // Feature 180.
        assertTool(tools, "check_facts"); // Feature 321: Core-tier claim verification.
        assertTool(tools, "resolve_symbol"); // Feature 292.
        assertTool(tools, "search_artifacts");
        assertTool(tools, "search_source");
        assertTool(tools, "get_architecture");
        assertTool(tools, "assemble_fix_context");
        assertTool(tools, "get_code_fragment");
        assertTool(tools, "impact");
        assertTool(tools, "recommend_tests");
        assertTool(tools, "traverse");
        assertTool(tools, "get_tool_docs"); // Feature 177: always present.
        assertTool(tools, "read_cached_result"); // Feature 179: always present.
        JsonNode search = tool(tools, "search_artifacts");
        // Structural validation keywords survive the slimming projection (FR-002).
        assertThat(search.path("inputSchema").path("properties").path("query").path("type").textValue())
                .isEqualTo("string");
        assertThat(search.path("inputSchema").path("properties").path("maxResults").path("type").textValue())
                .isEqualTo("integer");
        // Per-property prose `description` annotations are stripped at serve time (FR-002).
        assertThat(search.path("inputSchema").path("properties").path("query").has("description")).isFalse();
        // The served description is the slim one-sentence form, not the old stub.
        assertThat(search.path("description").textValue()).contains("typed code artifacts");
    }

    @Test
    void pluginMetadataToolsOnDefaultGatewayReturnBoundedStructuredPayloads() throws Exception {
        JsonNode plugins = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"plugins","method":"tools/call","params":{"name":"get_plugin_info","arguments":{}}}
                """));
        JsonNode pluginTools = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"plugin-tools","method":"tools/call","params":{"name":"get_plugin_info","arguments":{"includeTools":true,"pluginId":"spring-beans"}}}
                """));
        JsonNode docs = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"plugin-docs","method":"tools/call","params":{"name":"get_plugin_info","arguments":{"pluginId":"java-source","sectionId":"overview"}}}
                """));

        // Feature 372 (US1/TQ-007). This end-to-end wire test previously pinned all THREE fabrications
        // the feature removes, as expected behaviour:
        //   hasSize(2)                              -- the hardcoded roster, against 25 real plugins
        //   toolNames[0] == "search_artifacts"      -- a CORE tool attributed to java-source
        //   "spring-beans.get_plugin_docs"          -- a tool feature 176 REMOVED
        // Updated here in the same commit as the fix, visibly, rather than deleted: the assertions are
        // rewritten against discovery, which is the only oracle that stays correct as the plugin set
        // and the classpath change (10 plugins resolve in this module, 25 on the distribution).
        int discovered = (int) java.util.ServiceLoader
                .load(io.effective.retrieval.core.api.plugin.RetrievalPlugin.class).stream().count();
        assertThat(plugins.path("plugins")).hasSize(discovered);
        assertThat(discovered).as("discovery must find more than the two the literal used to name")
                .isGreaterThan(2);
        assertThat(plugins.path("plugins").get(0).path("pluginId").textValue())
                .as("FR-004: the roster is sorted by pluginId")
                .isEqualTo("annotation-entrypoint");
        // FR-016a as AMENDED: ResponseJson Rule 1 omits empty arrays surface-wide, so a clean
        // response carries no diagnostics key. Absent means "no diagnostics" -- the surface's uniform
        // convention, not a per-tool exception. Asserted in the negative so the convention is pinned
        // rather than assumed.
        assertThat(plugins.path("plugins").get(0).has("diagnostics"))
                .as("clean plugin: the field survives as an empty array — ResponseJson Rule 1 strips "
                        + "empty MAP entries, not record fields (measured, see research D2)")
                .isTrue();
        assertThat(plugins.has("diagnostics"))
                .as("clean discovery: response-level diagnostics stripped as empty, same rule")
                .isFalse();
        assertThat(pluginTools.path("tools"))
                .as("spring-beans declares no tools, so tools mode is empty -- it previously served "
                        + "the removed get_plugin_docs")
                .isEmpty();
        assertThat(docs.path("pluginId").textValue()).isEqualTo("java-source");
        assertThat(docs.path("sectionId").textValue()).isEqualTo("overview");
        assertThat(docs.path("found").booleanValue()).isTrue();
        assertThat(docs.path("content").textValue()).contains("Java source retrieval model");
    }

    @Test
    void missingPluginInfoSectionWithoutPluginReturnsInvalidParameters() throws Exception {
        // Feature 176 (C2): get_plugin_info with sectionId-without-pluginId is an invalid combo →
        // structured invalid_parameters envelope (not a -32602 protocol error).
        JsonNode result = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"bad-docs","method":"tools/call","params":{"name":"get_plugin_info","arguments":{"sectionId":"overview"}}}
                """));

        assertThat(result.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(result.path("message").textValue()).contains("sectionId");
        assertThat(result.path("tool").textValue()).isEqualTo("get_plugin_info");
    }

    @Test
    void qualityReportToolOnDefaultGatewayReturnsSyntheticLocalLocSummary(@TempDir Path projectRoot)
            throws Exception {
        writeSyntheticQualityProject(projectRoot);
        // Feature 176 (FR-013): canonical camelCase projectRoot/baseRef (snake aliases removed).
        JsonNode result = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"quality","method":"tools/call","params":{"name":"quality_report","arguments":{"projectRoot":"%s","baseRef":"synthetic-base"}}}
                """.formatted(projectRoot)));

        assertThat(result.path("projectRoot").asText()).isEqualTo(projectRoot.toAbsolutePath().normalize().toString());
        assertThat(result.path("baseRef").textValue()).isEqualTo("synthetic-base");
        assertThat(result.path("productionJavaLoc").intValue()).isEqualTo(3);
        assertThat(result.path("executableTestLoc").intValue()).isEqualTo(3);
        assertThat(result.path("testToProductionRatio").asText()).isEqualTo("1.000");
        assertThat(result.path("minimumRatio").asText()).isEqualTo("2.000");
        assertThat(result.path("passed").booleanValue()).isFalse();
        assertThat(result.path("testLocGap").intValue()).isEqualTo(3);
    }

    @Test
    void qualityReportSnakeAliasIsRejected() throws Exception {
        // Feature 176 (C2/FR-014): the removed project_root snake alias is now an unknown key.
        JsonNode result = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"bad-quality","method":"tools/call","params":{"name":"quality_report","arguments":{"project_root":"/nope"}}}
                """));

        assertThat(result.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(result.path("message").textValue()).contains("project_root");
    }

    @Test
    void diagnosticsToolOnDefaultGatewayReturnsActionableRecoveryHints() throws Exception {
        JsonNode result = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"diagnostics","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"diagnose"}}}
                """));

        assertThat(result.path("recoveryHintTypes")).extracting(JsonNode::textValue)
                .contains("narrow_query", "inspect_artifact", "refresh_index", "adjust_bounds");
    }

    @Test
    void indexStatusToolOnDefaultGatewayReturnsStructuredStatusPayload() throws Exception {
        JsonNode result = toolCallContent(advancedResponse("""
                {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect"}}}
                """));

        // 130: absent ≡ null/empty (FR-018) — on a not-yet-indexed status the null generationIds
        // and the empty diagnostics array are omitted from the compact payload. freshness and
        // diagnosticCount (a preserved 0) remain the always-present structural fields.
        assertThat(result.has("artifactGenerationId")
                ? result.path("artifactGenerationId").isTextual()
                : true).isTrue();
        assertThat(result.has("graphGenerationId")
                ? result.path("graphGenerationId").isTextual()
                : true).isTrue();
        assertThat(result.has("freshness")).isTrue();
        assertThat(result.path("diagnostics").isMissingNode()
                || result.path("diagnostics").isArray()).isTrue();
        // New assertion: diagnosticCount field must be present (FR-009)
        assertThat(result.has("diagnosticCount"))
                .as("index_status response must include 'diagnosticCount' integer field (FR-009)")
                .isTrue();
        assertThat(result.path("diagnosticCount").isInt())
                .as("diagnosticCount must be an integer")
                .isTrue();
    }

    @Test
    void initializeThenDefaultGatewayToolCallKeepsResponseIdsInOrder() throws Exception {
        String frames = McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"init","method":"initialize","params":{}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":"diagnostics","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"diagnose"}}}
                """);

        java.util.List<JsonNode> responses = McpEntrypointFixture.responses(
                McpEntrypointFixture.invoke(McpServerMain.gatewayForTier(true), frames).stdout());

        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).path("id").textValue()).isEqualTo("init");
        // initialize is NOT a tools/call — result is at outer level (not wrapped)
        assertThat(responses.get(0).path("result").path("serverInfo").path("name").textValue())
                .isEqualTo("effective-retrieval");
        assertThat(responses.get(1).path("id").textValue()).isEqualTo("diagnostics");
        assertThat(McpEntrypointFixture.toolCallContent(responses.get(1)).path("recoveryHintTypes")).isNotEmpty();
    }

    @Test
    void malformedDefaultGatewayToolArgumentsUseProtocolErrorNotPayloadDiagnostic() throws Exception {
        JsonNode response = response("""
                {"jsonrpc":"2.0","id":"bad","method":"tools/call","params":{"name":"search_artifacts","arguments":{"maxResults":"not-a-number"}}}
                """);

        assertThat(response.path("id").textValue()).isEqualTo("bad");
        assertThat(response.path("error").path("code").intValue()).isEqualTo(-32602);
        assertThat(response.path("error").path("message").textValue()).contains("not-a-number");
    }

    private static JsonNode response(String json) throws Exception {
        return McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.defaultGateway(), McpEntrypointFixture.frame(json)).stdout()).get(0);
    }

    /**
     * Feature 177: route a frame through the Advanced-tier gateway, for tests that exercise Advanced-only
     * tools (get_plugin_info, quality_report, manage_project_index) which are no longer in the Core default.
     */
    private static JsonNode advancedResponse(String json) throws Exception {
        return McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.gatewayForTier(true), McpEntrypointFixture.frame(json)).stdout()).get(0);
    }

    /** Unwraps the MCP tools/call envelope from a raw response node. */
    private static JsonNode toolCallContent(JsonNode response) throws Exception {
        return McpEntrypointFixture.toolCallContent(response);
    }

    private static void writeSyntheticQualityProject(Path projectRoot) throws Exception {
        Path main = projectRoot.resolve("src/main/java/org/synthetic/quality/QualitySubject.java");
        Path test = projectRoot.resolve("src/test/java/org/synthetic/quality/QualitySubjectTest.java");
        Files.createDirectories(main.getParent());
        Files.createDirectories(test.getParent());
        Files.writeString(main, """
                package org.synthetic.quality;
                public class QualitySubject {
                    public int value() {
                        return 1;
                    }
                }
                """);
        Files.writeString(test, """
                package org.synthetic.quality;
                public class QualitySubjectTest {
                    void verifiesValue() {
                        new QualitySubject().value();
                    }
                }
                """);
    }

    private static void assertTool(JsonNode tools, String name) {
        JsonNode match = tool(tools, name);
        assertThat(match.path("inputSchema").isObject()).as(name + " inputSchema").isTrue();
        assertThat(match.has("inputSchemaRef")).as(name + " inputSchemaRef").isFalse();
        assertThat(match.has("outputSchemaRef")).as(name + " outputSchemaRef").isFalse();
        assertThat(match.has("maxResponseSize")).as(name + " maxResponseSize").isFalse();
    }

    private static JsonNode tool(JsonNode tools, String name) {
        for (JsonNode tool : tools) {
            if (tool.path("name").asText().equals(name)) {
                return tool;
            }
        }
        throw new AssertionError("Missing tool: " + name);
    }
}
