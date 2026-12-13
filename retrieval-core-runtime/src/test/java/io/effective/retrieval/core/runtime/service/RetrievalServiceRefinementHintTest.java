package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalServiceRefinementHintTest {
    @TempDir
    Path projectRoot;

    @Test
    void broadPaginatedSearchReturnsDeterministicStructuredHints() {
        RetrievalService service = service(List.of(
                artifact("java.class:com.example.OrderServiceA", "java.class", "OrderServiceA", 1),
                artifact("spring.bean:orderServiceB", "spring.bean", "orderServiceB", 2),
                artifact("java.class:com.example.OrderServiceC", "java.class", "OrderServiceC", 3),
                artifact("spring.bean:orderServiceD", "spring.bean", "orderServiceD", 4)));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(0.0, 3, 32768), null);
        AgentNavigationResponse<RankedResult> repeated = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(0.0, 3, 32768), null);

        // Feature 507 (FR-006): no artifact is named OrderService, so the resolve pointer is appended LAST.
        assertThat(response.refinementHints()).extracting(RefinementHint::reason).containsExactly(
                SearchDiagnosticCodes.QUERY_EXPANDED,
                SearchDiagnosticCodes.TOO_MANY_RESULTS,
                SearchDiagnosticCodes.KIND_FILTER_SUGGESTED,
                SearchDiagnosticCodes.MIN_SCORE_SUGGESTED,
                SearchDiagnosticCodes.NO_EXACT_MATCH);
        assertThat(response.refinementHints()).isEqualTo(repeated.refinementHints());
        assertThat(response.refinementHints().get(0).suggestedPatch())
                .containsEntry("querySearched", List.of("orderservice", "order", "service"));
        assertThat(response.refinementHints().get(1).suggestedPatch())
                .containsEntry("cursor", response.continuation().cursor());
        assertThat(response.refinementHints().get(2).suggestedPatch()).containsEntry("kind", "java.class");
        assertThat(response.refinementHints().get(3).suggestedPatch()).containsEntry("minScore", 0.25);
    }

    @Test
    void kindFilterHintRequiresMixedVisibleKindsAndMissingKindFilter() {
        RetrievalService service = service(List.of(
                artifact("java.class:com.example.OrderServiceA", "java.class", "OrderServiceA", 1),
                artifact("spring.bean:orderServiceB", "spring.bean", "orderServiceB", 2)));

        AgentNavigationResponse<RankedResult> unfiltered = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(0.25, 10, 32768), null);
        AgentNavigationResponse<RankedResult> filtered = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(0.25, 10, 32768), null);

        assertThat(unfiltered.refinementHints()).extracting(RefinementHint::reason)
                .contains(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED);
        assertThat(filtered.refinementHints()).extracting(RefinementHint::reason)
                .doesNotContain(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED);
    }

    @Test
    void minScoreHintRequiresBroadOrTruncatedResultsBelowDefaultThreshold() {
        RetrievalService service = service(List.of(
                artifact("java.class:com.example.OrderServiceA", "java.class", "OrderServiceA", 1),
                artifact("java.class:com.example.OrderServiceB", "java.class", "OrderServiceB", 2),
                artifact("java.class:com.example.OrderServiceC", "java.class", "OrderServiceC", 3)));

        AgentNavigationResponse<RankedResult> belowDefault = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(0.0, 2, 32768), null);
        AgentNavigationResponse<RankedResult> atDefault = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(0.25, 2, 32768), null);

        assertThat(belowDefault.refinementHints()).extracting(RefinementHint::reason)
                .contains(SearchDiagnosticCodes.MIN_SCORE_SUGGESTED);
        assertThat(atDefault.refinementHints()).extracting(RefinementHint::reason)
                .doesNotContain(SearchDiagnosticCodes.MIN_SCORE_SUGGESTED);
    }

    @Test
    void emptyAndAlreadyNarrowSearchesDoNotEmitUnapprovedHintReasons() {
        RetrievalService service = service(List.of(
                artifact("java.class:com.example.OrderServiceA", "java.class", "OrderServiceA", 1)));

        AgentNavigationResponse<RankedResult> empty = service.searchArtifactsForAgent("InvoiceController",
                null, "orders", controls(0.0, 10, 32768), null);
        AgentNavigationResponse<RankedResult> narrow = service.searchArtifactsForAgent("OrderServiceA",
                "java.class", "orders", controls(0.25, 10, 32768), null);

        // empty result set → none of the narrowing hints (visible.isEmpty() short-circuits). Feature 507: the
        // one hint an empty page may carry is the resolve pointer, since no artifact is named InvoiceController.
        assertThat(empty.refinementHints()).extracting(RefinementHint::reason)
                .containsExactly(SearchDiagnosticCodes.NO_EXACT_MATCH);
        // narrow result set still surfaces the 052 QUERY_EXPANDED hint — it is an
        // approved reason in SearchDiagnosticCodes.all() — but no TOO_MANY/KIND/MIN
        // hints fire because the query was already narrow.
        assertThat(narrow.refinementHints()).extracting(RefinementHint::reason).containsExactly(
                SearchDiagnosticCodes.QUERY_EXPANDED);
    }

    @Test
    void matchedTokensPopulatedForExpandedCamelCaseQuery() {
        // Multi-token query "container search" → analyzer set [container, search]
        // hits the searchableText of IndexCoordinator (which has those words
        // separately). multiTokenProbe finds no name-match (no doc has nameNormalized
        // containing "container" as substring) → falls through to BM25. BM25's
        // matchedTokens carries the analyzer ∪ expansion union.
        RetrievalService service = service(List.of(
                expansionArtifact("java.class:com.example.search.IndexCoordinator", "IndexCoordinator",
                        "coordinates the container module that drives the index search subsystem")));

        // Feature 133: "container search" is a legitimate free-text query whose tokens are not whole
        // name tokens of IndexCoordinator, so it is BM25-only with no support and is suppressed by
        // default; this test exercises the BM25 matchedTokens surface, so it opts into fuzzy fallback.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("container search",
                null, "orders", controls(0.0, 10, 32768).withIncludeFuzzyMatches(true), null);

        assertThat(response.data()).isNotEmpty();
        assertThat(response.data().getFirst().matchPhase().name()).isEqualTo("BM25");
        assertThat(response.data().getFirst().matchedTokens())
                .contains("container", "search");
    }

    @Test
    void matchedTokensEmptyForNonExpandingExactIdQuery() {
        RetrievalService service = service(List.of(
                artifact("java.class:com.example.OrderServiceA", "java.class", "OrderServiceA", 1)));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "java.class:com.example.OrderServiceA", null, "orders",
                controls(0.0, 10, 32768), null);

        // FR-007: exact-id phase reports matchedTokens = [normalizedQuery],
        // not empty. Verify the field is the single normalized id (lowercase).
        assertThat(response.data()).isNotEmpty();
        assertThat(response.data().getFirst().matchPhase().name()).isEqualTo("EXACT");
        assertThat(response.data().getFirst().matchedTokens())
                .containsExactly("java.class:com.example.orderservicea");
    }

    @Test
    void applyingKindPatchReducesResultCount() {
        RetrievalService service = service(List.of(
                artifact("java.class:com.example.OrderServiceA", "java.class", "OrderServiceA", 1),
                artifact("spring.bean:orderServiceB", "spring.bean", "orderServiceB", 2),
                artifact("java.class:com.example.OrderServiceC", "java.class", "OrderServiceC", 3)));

        AgentNavigationResponse<RankedResult> broad = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(0.25, 10, 32768), null);
        String suggestedKind = String.valueOf(broad.refinementHints().stream()
                .filter(hint -> SearchDiagnosticCodes.KIND_FILTER_SUGGESTED.equals(hint.reason()))
                .findFirst().orElseThrow().suggestedPatch().get("kind"));
        AgentNavigationResponse<RankedResult> narrowed = service.searchArtifactsForAgent("OrderService",
                suggestedKind, "orders", controls(0.25, 10, 32768), null);

        assertThat(broad.data()).hasSize(3);
        assertThat(narrowed.data()).hasSizeLessThan(broad.data().size());
        assertThat(narrowed.data()).allSatisfy(result -> assertThat(result.artifactId()).startsWith(suggestedKind));
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-020");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private Artifact expansionArtifact(String id, String name, String searchableText) {
        Evidence evidence = new Evidence("hint-test", "src/" + name, 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name,
                "summary " + name, searchableText, evidence.sourcePath() + ":L1",
                Map.of(), "hint-test", "generation-020", List.of(evidence));
    }

    private Artifact artifact(String id, String kind, String name, int line) {
        Evidence evidence = new Evidence("hint-test", "src/" + name, line, line, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, "com.example." + name,
                "summary " + name, "OrderService " + name,
                evidence.sourcePath() + ":L" + line, Map.of(), "hint-test", "generation-020",
                List.of(evidence));
    }

    private RetrievalControls controls(double minScore, int maxResults, int maxResponseSize) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, 8, 8, 200,
                true, Set.of(), Set.of());
    }
}
