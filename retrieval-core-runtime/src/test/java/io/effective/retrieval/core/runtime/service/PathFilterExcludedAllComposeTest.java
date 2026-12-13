package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 226 (T015, AC4): composed over-constraint surfaces BOTH causes. The probe strips ONLY
 * pathFilter and RETAINS the positional kindFilter, so the fixture excludes by BOTH axes and the
 * probe recovers a kind-matching artifact that lives outside the pathFilter.
 *
 * <p>STRUCTURED-kind composition is OUT OF SCOPE (D-REV6): {@code retrieval.over_constrained} fires
 * purely on the POSITIONAL kindFilter/moduleFilter, not on {@code QueryFilters.kindFilter()}. This
 * fixture therefore uses the POSITIONAL kindFilter argument.
 */
class PathFilterExcludedAllComposeTest {

    private static Artifact method(String seq, String sourceLocation) {
        String id = "java.method:" + seq;
        String name = "OrderService" + seq;
        Evidence evidence = new Evidence("226-test", sourceLocation, 1, 1, "snippet", "fixture",
                Confidence.EXACT);
        return new Artifact(id, "java.method", "orders", name, "com.example." + name, "summary " + name,
                name, sourceLocation, Map.of(), "java-source", "generation-226", List.of(evidence));
    }

    private static RetrievalControls controls(Set<String> globs) {
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, globs);
        return new RetrievalControls(0.0, 50, 32768, 8, 8, 200, true, Set.of(), Set.of())
                .withQueryFilters(filters);
    }

    @Test
    void positionalKindAndPathBothExcludeAllSurfacesBothCodesInStableOrder() {
        // A java.method matching "OrderService" lives at src/test (outside src/main/**). The positional
        // kindFilter=java.method is retained by the probe; the pathFilter is what removed it. Primary:
        // empty (path excludes). Probe (path stripped, kind kept): recovers the method ⇒ both fire.
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(method("M", "src/test/M.java:L1")));
        service.withFreshness("CURRENT");

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                "java.method", null, controls(Set.of("src/main/**")), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(
                "retrieval.over_constrained", SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(response.refinementHints())
                .filteredOn(hint -> hint.reason().equals(SearchDiagnosticCodes.PATH_EXCLUDED_ALL))
                .singleElement()
                .satisfies(hint -> {
                    assertThat(hint.suggestedPatch()).isNotEmpty();
                    assertThat(hint.expectedEffect()).contains("pathFilter");
                });
    }
}
