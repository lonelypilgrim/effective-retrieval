package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.workflow.RecoveryHint;
import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import io.effective.retrieval.core.runtime.workflow.RetrievalFailureDiagnosticService;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 267 (US2 / FR-010 / SC-005): standing absence guard for the retired
 * {@code recommend_next_steps} tool. This is the SOLE file allowed to name the
 * removed tool (the single SC-002 grep exclusion) — it names it ONLY to assert
 * its ABSENCE. Any accidental re-registration / re-documentation re-introduces
 * the tool and turns one of these assertions RED.
 */
class RecommendNextStepsRemovedGuardTest {

    private static final String REMOVED = "recommend_next_steps";

    @Test
    void removedToolIsAbsentFromBothServedTierSurfaces() {
        // Arrange: enumerate both the Core and Advanced served tool sets.
        Set<String> core = servedNames(McpServerMain.gatewayForTier(false));
        Set<String> advanced = servedNames(McpServerMain.gatewayForTier(true));

        // Assert: the removed tool appears in NEITHER tier; counts stay at the post-removal surface.
        assertThat(core).doesNotContain(REMOVED).hasSize(13);
        // Feature 272: + structural_search (Advanced-only) → 28; Feature 292: + resolve_symbol → 29.
        assertThat(advanced).doesNotContain(REMOVED).hasSize(30);
    }

    @Test
    void removedToolIsAbsentFromTheDocumentedCatalog() {
        // Act: read the get_tool_docs documented tool set.
        List<String> documented = ToolDocsService.toolNames();

        // Assert: no documented entry names the removed tool.
        assertThat(documented).doesNotContain(REMOVED);
    }

    @Test
    void removedToolSchemaResourceIsNotOnTheClasspath() {
        // Assert: the deleted JSON schema resource is gone from the classpath.
        assertThat(getClass().getResource("/mcp/tools/" + REMOVED + ".schema.json")).isNull();
    }

    @Test
    void noServedRecoveryHintOnARetainedPathTargetsTheRemovedTool() {
        // Arrange + Act: drive a REAL retained emission path (the SHARED survivor
        // RetrievalFailureDiagnosticService → RecoveryHintBuilder) so the assertion
        // exercises an actual non-empty hint set, not a vacuous empty one.
        List<WorkflowDiagnostic> emitted = List.of(
                new RetrievalFailureDiagnosticService().wrongSurfaceNoResult(
                        "jsp.template", List.of("struts.route-entrypoint", "spring.beans")),
                new RetrievalFailureDiagnosticService().broadQuery(),
                new RetrievalFailureDiagnosticService().overConstrained());

        List<RecoveryHint> hints = emitted.stream()
                .flatMap(diagnostic -> diagnostic.recoveryHints().stream())
                .collect(Collectors.toList());

        // Guard: the emission path must actually produce hints (non-vacuous).
        assertThat(hints).isNotEmpty();
        // Assert: no live recovery hint targets the removed tool.
        assertThat(hints).noneMatch(hint -> REMOVED.equals(hint.targetTool()));
    }

    private static Set<String> servedNames(McpToolGateway gateway) {
        return gateway.descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }
}
