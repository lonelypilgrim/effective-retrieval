package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import io.effective.retrieval.mcp.tools.ExplainStackTraceTool;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (FR-035 — T054 guard) — {@code get_tool_docs} serves a COMPLETE manual for the new
 * tool: purpose, input contract, the full status/reason vocabulary, the recommendation rule
 * summary, bounds, and deferral behavior (177 FIX1: rich prose, lossless vs the slim served
 * description). Asserted over the REAL registered get_tool_docs surface, not the constant alone.
 */
class ExplainStackTraceDocsAndDeterminismTest {

    @Test
    void getToolDocsServesTheCompleteManualVocabulary() {
        McpToolGateway advanced = McpServerMain.gatewayForTier(true);
        Object result = advanced.invoke("get_tool_docs",
                Map.of("toolName", "explain_stack_trace"));
        String served = String.valueOf(result);

        // Input contract + bounds (FR-001/FR-017).
        assertThat(served).contains("stackTrace").contains("65536").contains("300");
        // Status vocabulary (FR-019..FR-022) — every rung named.
        assertThat(served).contains("exact").contains("ambiguous_overload")
                .contains("class_only").contains("unmapped");
        // Reason vocabulary — every pinned reason + the I1 javax honesty note.
        assertThat(served).contains("synthetic").contains("jdk").contains("not_indexed")
                .contains("third_party").contains("javax");
        // Recommendation rule summary (FR-025..FR-028).
        assertThat(served).contains("deepest").contains("no_project_frame_resolved")
                .contains("assemble_fix_context");
        // Deferral behavior (FR-031).
        assertThat(served).contains("read_cached_result").contains("deferred");
        // Error contract (FR-018 / 175).
        assertThat(served).contains("explain_stack_trace.invalid_input")
                .contains("explain_stack_trace.not_indexed");
    }

    @Test
    void manualIsRicherThanTheSlimServedDescription() {
        // 177 FIX1: the MANUAL is the lossless prose; the served description stays slim.
        String manual = ExplainStackTraceTool.MANUAL;
        McpToolGateway advanced = McpServerMain.gatewayForTier(true);
        String description = advanced.descriptorFor("explain_stack_trace").orElseThrow().description();
        assertThat(description.length()).isLessThanOrEqualTo(220); // the description-gate budget.
        assertThat(manual.length()).isGreaterThan(description.length() * 5);
        // The slim description never mentions internals the manual owns (pinned split).
        assertThat(description).doesNotContain("read_cached_result");
    }
}
