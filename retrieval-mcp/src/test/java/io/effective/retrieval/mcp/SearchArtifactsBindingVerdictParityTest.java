package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 — {@code search_artifacts} routes its new {@code retrieval.not_indexed} through
 * feature 175's binding-verdict rewrite, exactly as {@code traverse} and {@code tracePath} do.
 *
 * <p>Feature 175 replaces the generic code with the binding verdict ({@code index.not_indexed},
 * {@code index.incompatible_index}, {@code mcp.multiple_indexed_projects}) whenever one is
 * available. Before 317, {@code search_artifacts} never emitted the generic code, so it had nothing
 * to rewrite; now that it does, skipping the rewrite would let one facade state be described by two
 * different codes depending on which tool the agent called. Found by the final review.
 *
 * <p><b>What this test reaches, stated rather than implied.</b> The embedded
 * {@code McpRetrievalFacade(RetrievalService)} constructor leaves {@code runtimeFactory} null, so
 * {@code ensureAutoBound} is a no-op and the fixture is hermetic — but for the same reason
 * {@code diagnoseUnbound()} has no coordinator with which to reach a verdict. The arm exercised here
 * is therefore <b>no verdict available → the generic code stands</b>, plus the guard that the
 * rewrite cannot fire on a response that never carried the code. The verdict arm shares
 * {@code unboundDiagnosisFor} and {@code replaceNotIndexedCode} with {@code traverse}, whose own
 * feature-175 tests cover it; a second verdict fixture here would re-test their machinery rather
 * than this feature's wiring.
 */
class SearchArtifactsBindingVerdictParityTest {

    @Test
    void withNoBindingVerdictAvailableTheGenericCodeStands() {
        // The rewrite must be conditional, not unconditional: with nothing to rewrite TO, replacing
        // the code would hand the agent a verdict the facade never actually reached.
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());

        AgentNavigationResponse<RankedResult> search = facade.searchArtifactsForAgent(
                "PatientService", null, null, RetrievalControls.defaults(), null, false, false, false);

        assertThat(search.diagnostics()).contains("retrieval.not_indexed");
        assertThat(search.diagnostics()).doesNotContain("index.not_indexed",
                "index.incompatible_index", "mcp.multiple_indexed_projects");
    }

    @Test
    void theRewriteNeverFiresOnAResponseThatDoesNotCarryTheGenericCode() {
        // Guards the second half of the condition: a response with no `retrieval.not_indexed` passes
        // through untouched, so the rewrite cannot inject an index-state code onto a result that had
        // a different, higher-precedence explanation.
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());

        AgentNavigationResponse<RankedResult> search = facade.searchArtifactsForAgent(
                "", null, null, RetrievalControls.defaults(), null, false, false, false);

        // An empty query is answered by feature 257's enumeration code, which owns the empty result
        // ahead of the not-indexed gate — so no index-state code appears at all.
        assertThat(search.diagnostics()).containsExactly("search.empty_query_no_enumeration");
    }
}
