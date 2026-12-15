package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — completeness on {@code explain_related}, and specifically SC-008a: on this surface the
 * empty+capped state is only visible through {@code whyNot}.
 */
class ExplainRelatedCompletenessTest {

    @Test
    void aNonEmptyUncutTraceCarriesNoCompletenessKey() {
        assertThat(ExplainRelatedTool.toPayload(trace(List.of(path()), null, false), null))
                .doesNotContainKey("completeness");
    }

    @Test
    void anEmptyTraceSaysEmptyAndPrecedesPaths() {
        Map<String, Object> payload = ExplainRelatedTool.toPayload(
                trace(List.of(), new WhyNot(WhyNot.NO_PATH_WITHIN_BOUNDS, "none", "a:1", "a:2", 20, null),
                        false), null);

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "empty").doesNotContainKey("bounds");

        List<String> keys = new ArrayList<>(payload.keySet());
        assertThat(keys.indexOf("completeness")).isEqualTo(keys.indexOf("paths") - 1);
    }

    @Test
    void aBudgetExhaustedEmptyTraceIsBudgetPartialEvenThoughTruncatedIsFalse() {
        ProofTrace t = trace(List.of(),
                new WhyNot(WhyNot.SEARCH_BUDGET_EXHAUSTED, "budget", "a:1", "a:2", 20, Boolean.TRUE),
                false);

        assertThat(t.truncated())
                .as("the flag really is false here — every zero-path return goes through whyNotTrace, "
                        + "which hardcodes it. This assertion pins the premise the next one depends on, "
                        + "so a future change that starts setting the flag cannot quietly make the "
                        + "budget-partial cell pass for the wrong reason")
                .isFalse();

        @SuppressWarnings("unchecked")
        Map<String, Object> block =
                (Map<String, Object>) ExplainRelatedTool.toPayload(t, null).get("completeness");
        assertThat(block)
                .as("a flag-based detector would call this 'empty' and hand the agent an unearned "
                        + "negative about the program")
                .containsEntry("state", "budget-partial");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
        assertThat(bounds.get(0)).containsEntry("name", "traceNodeBudget")
                .containsEntry("relaxable", false);
    }

    @Test
    void aTruncatedNonEmptyTraceNamesMaxPaths() {
        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) ExplainRelatedTool
                .toPayload(trace(List.of(path()), null, true), null).get("completeness");

        assertThat(block).containsEntry("state", "truncated");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
        assertThat(bounds.get(0)).containsEntry("name", "maxPaths").containsEntry("relaxable", true);
    }

    @Test
    void theExistingWhyNotBlockIsUnchangedAndCoexists() {
        Map<String, Object> payload = ExplainRelatedTool.toPayload(
                trace(List.of(), new WhyNot(WhyNot.SEARCH_BUDGET_EXHAUSTED, "budget", "a:1", "a:2", 20,
                        Boolean.TRUE), false), null);

        assertThat(payload)
                .as("FR-011: the two answer different questions — whyNot says why THIS query found "
                        + "nothing, completeness says what may be concluded from that. Neither wraps the "
                        + "other, and feature 337's absence_not_trustworthy must stay reachable by code")
                .containsKey("whyNot").containsKey("completeness");
        @SuppressWarnings("unchecked")
        Map<String, Object> whyNot = (Map<String, Object>) payload.get("whyNot");
        assertThat(whyNot).containsEntry("reason", WhyNot.SEARCH_BUDGET_EXHAUSTED);
    }

    @Test
    void anEmptyTraceCarriesThePostureOfTheRegistryItWasServedWith() {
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
        Map<String, Object> block = (Map<String, Object>) ExplainRelatedTool.toPayload(
                trace(List.of(), new WhyNot(WhyNot.NO_PATH_WITHIN_BOUNDS, "none", "a:1", "a:2", 20, null),
                        false), registry).get("completeness");

        assertThat(block)
                .as("this surface had NO posture assertion at all until the second review pass: every "
                        + "cell passed a null registry, so nothing verified that explain_related ever "
                        + "emits a posture at any layer")
                .containsEntry("posture", "open");
    }

    @Test
    void aPartialProofWithPathsNamesTheWorkBudget() {
        ProofTrace trace = new ProofTrace("a:1", "a:2", "gen-1", "FRESH", "proof",
                List.of(path()), null, List.of(), true, List.of("trace.search_budget_exhausted"));

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) ExplainRelatedTool.toPayload(trace, null).get("completeness");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");

        assertThat(block).containsEntry("state", "truncated");
        assertThat(bounds).singleElement().satisfies(bound ->
                assertThat(bound).containsEntry("name", "traceNodeBudget").containsEntry("relaxable", false));
    }

    @Test
    void postureDependsOnRequestedScopeNotObservedEdges(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        var calls = new io.effective.retrieval.core.api.model.EdgeTypeDeclaration("calls", "calls", "EXACT", 1,
                false, io.effective.retrieval.core.api.model.claims.NegativeClaimPosture.CLOSED);
        var registry = io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry.build(
                List.of(new io.effective.retrieval.core.api.model.PluginDescriptor("fixture", "1",
                        List.of(), List.of(), List.of(), List.of("calls"), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(calls))), null);
        var tool = new ExplainRelatedTool(new io.effective.retrieval.mcp.McpRetrievalFacade(
                io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.withShortcuts(root)));
        for (var types : List.of(List.of("calls"), List.of("calls", "typo"), List.of("typo"))) {
            ProofTrace miss = (ProofTrace) tool.handle(Map.of(
                    "from", io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P3,
                    "to", io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P1,
                    "allowedLinkTypes", types));
            Map<String, Object> payload = ExplainRelatedTool.toPayload(miss, registry);
            assertThat(payload).containsEntry("allowedLinkTypes", types);
            assertThat(miss.paths()).isEmpty();
            Map<?, ?> block = (Map<?, ?>) payload.get("completeness");
            assertThat(block.get("state")).isEqualTo("empty");
            assertThat(block.get("posture")).isEqualTo(types.contains("typo") ? "open" : "closed");
        }
    }

    private static ProofPath path() {
        ProofHop hop = new ProofHop("a:1", "calls", "a:2", "EXACT", null, null, false, List.of());
        return new ProofPath(List.of(hop), 1, "EXACT", Map.of("EXACT", 1), 1.0);
    }

    private static ProofTrace trace(List<ProofPath> paths, WhyNot whyNot, boolean truncated) {
        return new ProofTrace("a:1", "a:2", "gen-1", "FRESH", "proof", paths, whyNot, List.of(),
                truncated, List.of());
    }
}
