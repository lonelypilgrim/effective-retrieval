package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 226 (T007/T008/T009/T010/T013): in-memory-backed service coverage for the
 * {@code filter.path_excluded_all} honest-emptiness signal. Trigger semantics only — the in-memory
 * fallback is intentionally looser than Lucene (D-REV5); a real-Lucene trigger lives in
 * {@code PathExcludedAllLuceneTriggerTest}. All assertions are EXACT (ordered diagnostic-list
 * equality, exact refinementHint presence/shape, full-list equality for ABSENT cases).
 */
class PathFilterExcludedAllDiagnosticTest {

    /** A name containing the query substring matches as PROBE; pathFilter / kind then partition them. */
    private static Artifact artifact(String seq, String sourceLocation, String kind) {
        String id = kind + ":" + seq;
        String name = "OrderService" + seq;
        Evidence evidence = new Evidence("226-test", sourceLocation, 1, 1, "snippet", "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, "com.example." + name, "summary " + name,
                name, sourceLocation, Map.of(), "java-source", "generation-226", List.of(evidence));
    }

    private static Artifact testPathClass(String seq) {
        return artifact(seq, "src/test/" + seq + ".java:L1", "java.class");
    }

    private static RetrievalService freshService(List<Artifact> artifacts) {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(artifacts);
        return service.withFreshness("CURRENT");
    }

    private static RetrievalControls controls(QueryFilters filters) {
        return new RetrievalControls(0.0, 50, 32768, 8, 8, 200, true, Set.of(), Set.of())
                .withQueryFilters(filters);
    }

    private static QueryFilters pathFilter(Set<String> globs) {
        return new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, globs);
    }

    // ---- AC1: fires on the single (path-only) axis -------------------------------------------------

    @Test
    void pathFilterExcludingAllMatchesEmitsSignalOnBothCarriers() {
        RetrievalService service = freshService(List.of(testPathClass("A"), testPathClass("B")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(response.diagnostics()).doesNotContain("retrieval.no_results");
        assertThat(response.refinementHints())
                .filteredOn(hint -> hint.reason().equals(SearchDiagnosticCodes.PATH_EXCLUDED_ALL))
                .singleElement()
                .satisfies(hint -> {
                    assertThat(hint.reason()).isEqualTo(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
                    assertThat(hint.suggestedPatch()).isNotEmpty();
                    assertThat(hint.expectedEffect()).isNotBlank();
                    assertThat(hint.expectedEffect()).contains("pathFilter");
                });
    }

    // ---- AC3: pathFilter retains a result ⇒ no false positive, probe not consulted -----------------

    @Test
    void pathFilterThatRetainsResultsDoesNotEmitSignal() {
        RetrievalService service = freshService(List.of(
                artifact("M", "src/main/M.java:L1", "java.class"),
                testPathClass("B")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly("java.class:M");
        assertThat(response.diagnostics()).isEmpty();
        assertThat(response.refinementHints())
                .noneMatch(hint -> hint.reason().equals(SearchDiagnosticCodes.PATH_EXCLUDED_ALL));
    }

    // ---- AC6: determinism across Set-glob insertion-order differences ------------------------------

    @Test
    void identicalRequestWithReorderedGlobsYieldsByteIdenticalDiagnosticsAndHints() {
        RetrievalService service = freshService(List.of(testPathClass("A"), testPathClass("B")));

        AgentNavigationResponse<RankedResult> first = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(linkedSet("src/main/**", "src/gen/**"))), null);
        AgentNavigationResponse<RankedResult> second = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(linkedSet("src/gen/**", "src/main/**"))), null);

        assertThat(first.diagnostics()).isEqualTo(second.diagnostics());
        List<RefinementHint> firstPath = pathHints(first);
        List<RefinementHint> secondPath = pathHints(second);
        assertThat(firstPath).hasSize(1);
        assertThat(secondPath).hasSize(1);
        assertThat(firstPath.getFirst().reason()).isEqualTo(secondPath.getFirst().reason());
        assertThat(firstPath.getFirst().suggestedPatch()).isEqualTo(secondPath.getFirst().suggestedPatch());
        assertThat(firstPath.getFirst().expectedEffect()).isEqualTo(secondPath.getFirst().expectedEffect());
    }

    // ---- AC5: stale generation ⇒ probe SKIPPED, stale branch wins ----------------------------------

    @Test
    void staleGenerationSkipsProbeAndEmitsOnlyStaleGeneration() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(testPathClass("A"), testPathClass("B")));
        service.withFreshness("STALE");

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.diagnostics()).containsExactly("retrieval.stale_generation");
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(pathHints(response)).isEmpty();
    }

    // ---- AC7: hot path (results returned) never emits the signal -----------------------------------

    @Test
    void resultsReturnedHotPathDoesNotEmitSignal() {
        RetrievalService service = freshService(List.of(artifact("M", "src/main/M.java:L1", "java.class")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly("java.class:M");
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(pathHints(response)).isEmpty();
    }

    // ---- FR-006: probe does not recover (genuine miss under the path scope) ------------------------

    @Test
    void probeThatRecoversNothingFallsBackToNoResults() {
        // No artifact name contains the query, so removing the pathFilter recovers nothing.
        RetrievalService service = freshService(List.of(testPathClass("A")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("NoSuchSymbol",
                null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly("retrieval.no_results");
        assertThat(pathHints(response)).isEmpty();
    }

    // ---- FR-009: all-invalid (leading-slash) pathFilter ⇒ invalid_path_filter only -----------------

    @Test
    void allInvalidPathFilterEmitsInvalidPathFilterAndNotPathExcludedAll() {
        RetrievalService service = freshService(List.of(testPathClass("A"), testPathClass("B")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(Set.of("/src/main/**"))), null);

        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(pathHints(response)).isEmpty();
    }

    // ---- FR-010: partially-invalid pathFilter whose valid glob excludes all + probe recovers --------

    @Test
    void partiallyInvalidPathFilterEmitsBothInvalidAndPathExcludedAllWithValidGlobsOnly() {
        RetrievalService service = freshService(List.of(testPathClass("A"), testPathClass("B")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, null, controls(pathFilter(linkedSet("/bad/**", "src/main/**"))), null);

        assertThat(response.diagnostics()).containsExactly(
                SearchDiagnosticCodes.INVALID_PATH_FILTER, SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        // The hint message echoes only the surviving VALID glob (the malformed one is never rendered).
        assertThat(pathHints(response)).singleElement().satisfies(hint -> {
            assertThat(hint.expectedEffect()).contains("src/main/**");
            assertThat(hint.expectedEffect()).doesNotContain("/bad/**");
        });
    }

    // ---- FR-011: BM25 suppression precedence (no path signal) --------------------------------------
    // Covered on the real-Lucene path (PathExcludedAllLuceneTriggerTest
    // #bm25SuppressedEmptyWithPathFilterEmitsSuppressionNotPathExcludedAll, same package): the
    // in-memory match() never emits BM25 phase, so bm25Suppressed is structurally unreachable here.
    // The probe gate explicitly returns false when bm25Suppressed (pathExcludedAllProbe), pinned there.

    // ---- AC2 / AC2b: genuinely-empty no-pathFilter paths are unchanged (T013) ----------------------

    @Test
    void noPathFilterGenuinelyEmptyEmitsOnlyNoResults() {
        RetrievalService service = freshService(List.of(testPathClass("A")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("NoSuchSymbol",
                null, null, controls(pathFilter(Set.of())), null);

        assertThat(response.diagnostics()).containsExactly("retrieval.no_results");
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(pathHints(response)).isEmpty();
    }

    @Test
    void noPathFilterPositionalKindOnlyEmitsOnlyOverConstrained() {
        RetrievalService service = freshService(List.of(testPathClass("A")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                "java.method", null, controls(pathFilter(Set.of())), null);

        assertThat(response.diagnostics()).containsExactly("retrieval.over_constrained");
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(pathHints(response)).isEmpty();
    }

    private static Set<String> linkedSet(String... values) {
        return new java.util.LinkedHashSet<>(List.of(values));
    }

    private static List<RefinementHint> pathHints(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream()
                .filter(hint -> hint.reason().equals(SearchDiagnosticCodes.PATH_EXCLUDED_ALL))
                .toList();
    }
}
