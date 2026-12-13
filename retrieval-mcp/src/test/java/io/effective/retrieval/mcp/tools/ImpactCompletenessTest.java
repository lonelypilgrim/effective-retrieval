package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — the completeness block on {@code impact} (SC-008 a/c/e/g + silence + adjacency).
 *
 * <p>{@code impact} is the host for the multi-bound cell (e) because it is the surface where two controls
 * can genuinely fire on one response. Note what is deliberately NOT used to drive the empty+capped cell:
 * {@code maxResults=0}. That would be empty-by-asking-for-zero — true by construction, and it would pass
 * with the budget-partial branch removed entirely.
 */
class ImpactCompletenessTest {

    @Test
    void aNonEmptyUncutResultCarriesNoCompletenessKey() {
        Map<String, Object> payload = ImpactTool.toPayload(result(List.of(hop()), null, List.of()), null);

        assertThat(payload)
                .as("silence is the signal that the visible rows are the whole answer (FR-004)")
                .doesNotContainKey("completeness");
    }

    @Test
    void anEmptyUncutResultSaysEmptyAndSitsImmediatelyBeforeTheRowList() {
        Map<String, Object> payload = ImpactTool.toPayload(result(List.of(), null, List.of()), null);

        assertThat(payload).containsKey("completeness");
        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "empty");
        assertThat(block)
                .as("no bound fired, so there is nothing for the agent to relax")
                .doesNotContainKey("bounds");

        List<String> keys = new ArrayList<>(payload.keySet());
        assertThat(keys.indexOf("completeness"))
                .as("FR-005: the block sits exactly one position before the row list, so an agent reading "
                        + "keys in order cannot reach a row without having seen it")
                .isEqualTo(keys.indexOf("impacted") - 1);
    }

    @Test
    void aCappedNonEmptyResultIsTruncatedAndNamesTheBound() {
        ContinuationMetadata cont = new ContinuationMetadata("c", 0, "impact", List.of(), true, List.of());
        Map<String, Object> payload = ImpactTool.toPayload(result(List.of(hop()), cont, List.of()), null);

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "truncated");
        assertThat(boundNames(block))
                .as("hasMore is the DETECTOR; maxResults is the control the agent would actually relax, "
                        + "and naming the detector would send it looking for a 'continuation' argument")
                .containsExactly("maxResults");
    }

    @Test
    void anEmptyResultWithASizeBoundIsBudgetPartialNotAbsence() {
        Map<String, Object> payload = ImpactTool.toPayload(
                result(List.of(), null, List.of(diagnostic("impact.response_item_exceeds_bound"))),
                null);

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("zero rows because the first item did not fit is NOT 'nothing depends on this'; "
                        + "reporting it as empty is the unearned negative this feature exists to stop")
                .containsEntry("state", "budget-partial");
        assertThat(boundNames(block)).containsExactly("maxResponseSize");
    }

    @Test
    void twoBoundsFiringOnOneResponseAreBothReportedInOrder() {
        ContinuationMetadata cont = new ContinuationMetadata("c", 0, "impact", List.of(), true, List.of());
        Map<String, Object> payload = ImpactTool.toPayload(
                result(List.of(hop()), cont,
                        List.of(diagnostic("impact.search_budget_exhausted"))),
                null);

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(boundNames(block))
                .as("FR-005b: result-count controls precede search-extent ones. Reporting only one of two "
                        + "firing bounds would send the agent to a retry that the other cuts again")
                .containsExactly("maxResults", "traceNodeBudget");
    }

    @Test
    void theServerSideNodeBudgetIsReportedAsNotRelaxable() {
        Map<String, Object> payload = ImpactTool.toPayload(
                result(List.of(), null, List.of(diagnostic("impact.search_budget_exhausted"))),
                null);

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
        assertThat(bounds).hasSize(1);
        assertThat(bounds.get(0))
                .as("traceNodeBudget is not in impact's input schema and no argument raises it "
                        + "(RetrievalService.java:1389); telling the agent it is relaxable would send it "
                        + "into a retry loop it cannot win")
                .containsEntry("name", "traceNodeBudget")
                .containsEntry("relaxable", false);
    }

    @Test
    void anEmptyResultCarriesThePostureOfTheRegistryItWasServedWith() {
        io.effective.retrieval.core.api.model.EdgeTypeDeclaration open =
                new io.effective.retrieval.core.api.model.EdgeTypeDeclaration("calls", "calls", "EXACT", 1,
                        false, io.effective.retrieval.core.api.model.claims.NegativeClaimPosture.OPEN);
        io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry =
                io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry.build(
                        List.of(new io.effective.retrieval.core.api.model.PluginDescriptor("fixture", "1",
                                List.of(), List.of(), List.of(), List.of("calls"), List.of(), List.of(),
                                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                                List.of(open))), null);

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) ImpactTool
                .toPayload(result(List.of(), null, List.of()), registry).get("completeness");

        assertThat(block)
                .as("SC-008(a) requires posture on this surface too. Every cell here previously passed a "
                        + "null registry, so the whole posture half could have been — and in fact was — "
                        + "unwired at the served call site without one test noticing")
                .containsEntry("posture", "open");
    }

    private static List<String> boundNames(Map<String, Object> block) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
        return bounds.stream().map(b -> (String) b.get("name")).toList();
    }

    private static Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, code, List.of(), null, List.of(), null, "g",
                "impact");
    }

    private static ImpactHop hop() {
        return new ImpactHop("java.method:A#m()", "java.method", "m", 1, "calls", "src/A.java:1-2",
                Confidence.EXACT);
    }

    private static ImpactResult result(List<ImpactHop> impacted, ContinuationMetadata cont,
            List<Diagnostic> diagnostics) {
        return new ImpactResult("java.class:A", impacted, null, cont, diagnostics,
                new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of()), null, null, null);
    }
}
