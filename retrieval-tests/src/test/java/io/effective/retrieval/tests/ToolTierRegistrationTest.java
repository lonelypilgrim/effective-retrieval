package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 177 (US3, FR-011..FR-016, SC-004): the startup env-var tier seam. Drives {@code gatewayForTier} and
 * the pure {@code advancedTier} env parser DIRECTLY (never mutating process env). Core-only default = 9;
 * advanced = 21; garbage → Core-only. {@code get_tool_docs} present in BOTH; an unregistered Advanced tool is
 * genuinely not invocable; the surface never varies within a process.
 */
class ToolTierRegistrationTest {
    // Feature 179 (FR-029): read_cached_result joins get_tool_docs as an always-present tool → Core = 10.
    private static final Set<String> CORE_NINE = new TreeSet<>(Set.of(
            "search_artifacts", "search_source", "get_code_fragment", "assemble_fix_context", "impact",
            "recommend_tests", "get_architecture", "traverse", "get_tool_docs", "read_cached_result",
            // Feature 180: assemble_related_context joins the Core tier → Core = 11.
            "assemble_related_context",
            // Feature 292: resolve_symbol joins the Core tier → Core = 12.
            "resolve_symbol",
            "check_facts")); // Feature 321.

    @Test
    void coreOnlyTierRegistersExactlyTheNineCoreTools() {
        Set<String> names = names(McpServerMain.gatewayForTier(false));

        assertThat(names).isEqualTo(CORE_NINE);
        assertThat(names).hasSize(13).contains("get_tool_docs", "read_cached_result", "assemble_related_context",
                "resolve_symbol", "check_facts");
    }

    @Test
    void advancedTierRegistersAllTwentyPlusGetToolDocs() {
        Set<String> names = names(McpServerMain.gatewayForTier(true));

        // Feature 191: + find_unreferenced (Advanced-only) → 24.
        // Feature 193: + explain_stack_trace (Advanced-only) → 25.
        // Feature 204: + query_graph (Advanced-only) → 26.
        // Feature 212: + assemble_review_context (Advanced-only) → 27.
        // Feature 236: + detect_smells (Advanced-only) → 28.
        // Feature 267: one tool retired → 27.
        // Feature 272: + structural_search (Advanced-only) → 28.
        // Feature 292: + resolve_symbol (Core-tier, also in Advanced) → 29.
        // Feature 321: + check_facts (Core-tier, also in Advanced) → 30.
        assertThat(names).hasSize(30).contains("get_tool_docs", "read_cached_result", "resolve_symbol",
                "check_facts");
        assertThat(names).containsAll(CORE_NINE);
        assertThat(names).contains(
                "get_artifact", "get_test_coverage", "validate_refactoring", "describe_artifact_structure",
                "get_cluster_info", "get_plugin_info", "quality_report", "explain_related", "trace_boundary_flow",
                "manage_project_index", "manage_snapshot",
                "find_unreferenced", // Feature 191.
                "explain_stack_trace", // Feature 193.
                "query_graph", // Feature 204.
                "assemble_review_context", // Feature 212.
                "detect_smells", // Feature 236.
                "structural_search"); // Feature 272.
    }

    @Test
    void getToolDocsIsPresentInBothTiers() {
        assertThat(names(McpServerMain.gatewayForTier(false))).contains("get_tool_docs");
        assertThat(names(McpServerMain.gatewayForTier(true))).contains("get_tool_docs");
    }

    @Test
    void garbageEnvValueParsesToCoreOnlyDefault() {
        // FR-012/SC-004: only the documented "advanced" value enables Advanced; everything else → Core-only.
        assertThat(McpServerMain.advancedTier(null)).isFalse();
        assertThat(McpServerMain.advancedTier("")).isFalse();
        assertThat(McpServerMain.advancedTier("   ")).isFalse();
        assertThat(McpServerMain.advancedTier("core")).isFalse();
        assertThat(McpServerMain.advancedTier("ADVANCED_PLUS")).isFalse();
        assertThat(McpServerMain.advancedTier("garbage")).isFalse();
        // The documented value is recognized case-insensitively + trimmed.
        assertThat(McpServerMain.advancedTier("advanced")).isTrue();
        assertThat(McpServerMain.advancedTier("  Advanced  ")).isTrue();
        assertThat(McpServerMain.advancedTier("ADVANCED")).isTrue();
    }

    @Test
    void garbageTierBuildsTheNineCoreToolsWithoutCrashing() {
        // A garbage env value resolves to advanced=false (Core-only) — building that gateway must not crash.
        Set<String> names = names(McpServerMain.gatewayForTier(McpServerMain.advancedTier("nonsense")));

        assertThat(names).isEqualTo(CORE_NINE);
    }

    @Test
    void invokingAnUnregisteredAdvancedToolInCoreOnlyModeIsAGenuineUnknownToolError() {
        McpToolGateway core = McpServerMain.gatewayForTier(false);

        assertThatThrownBy(() -> core.invoke("validate_refactoring", java.util.Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Plugin tool is not enabled: validate_refactoring");
    }

    @Test
    void theSurfaceNeverVariesWithinAProcess() {
        McpToolGateway core = McpServerMain.gatewayForTier(false);

        Set<String> first = names(core);
        Set<String> second = names(core);

        assertThat(first).isEqualTo(second).isEqualTo(CORE_NINE);
    }

    private static Set<String> names(McpToolGateway gateway) {
        return gateway.descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
