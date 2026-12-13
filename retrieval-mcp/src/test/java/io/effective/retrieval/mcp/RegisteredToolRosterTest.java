package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 441 (FR-006) — the roster helper is the gateway's own registration, per tier. */
class RegisteredToolRosterTest {

    @Test
    void eachTierIsExactlyWhatItsGatewayRegisters() {
        List<String> fullNames = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name).sorted().toList();
        List<String> coreNames = McpServerMain.gatewayForTier(false).descriptors().stream()
                .map(PluginToolDescriptor::name).sorted().toList();

        assertThat(RegisteredToolRoster.full()).containsExactlyElementsOf(fullNames);
        assertThat(RegisteredToolRoster.core()).containsExactlyElementsOf(coreNames);
    }

    @Test
    void coreIsAStrictSubsetOfFullAndBothCarryTheAlwaysPresentTools() {
        assertThat(RegisteredToolRoster.full()).containsAll(RegisteredToolRoster.core())
                .hasSizeGreaterThan(RegisteredToolRoster.core().size());
        assertThat(RegisteredToolRoster.full()).contains("get_tool_docs", "read_cached_result");
        assertThat(RegisteredToolRoster.core()).contains("get_tool_docs", "read_cached_result");
    }

    @Test
    void theRosterSizesAreAReviewedDiffInOnePlace() {
        // A tool added to or removed from either tier changes these numbers here, deliberately.
        assertThat(RegisteredToolRoster.full()).hasSize(30);
        assertThat(RegisteredToolRoster.core()).hasSize(13);
    }

    @Test
    void theTiersIncludeTheSixToolsTheRetiredHandListOmitted() {
        assertThat(RegisteredToolRoster.full()).contains("assemble_review_context", "check_facts",
                "get_tool_docs", "query_graph", "read_cached_result", "resolve_symbol");
    }
}
