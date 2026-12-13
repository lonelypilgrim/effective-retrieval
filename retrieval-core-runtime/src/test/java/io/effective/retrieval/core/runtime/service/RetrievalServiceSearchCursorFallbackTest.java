package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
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

class RetrievalServiceSearchCursorFallbackTest {
    @TempDir
    Path projectRoot;

    @Test
    void malformedCursorFallsBackToFirstPageWithDiagnostic() {
        Fixture fixture = fixture("generation-020");

        AgentNavigationResponse<RankedResult> response = fixture.service().searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(0.0, 1, 32768, 200), "not-a-valid-cursor");

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001");
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_CURSOR);
    }

    @Test
    void generationMismatchFallsBackToFirstPageWithDiagnostic() {
        Fixture fixture = fixture("generation-020");
        RetrievalControls controls = controls(0.0, 1, 32768, 200);
        String cursor = fixture.service().searchArtifactsForAgent("OrderService", "java.class", "orders",
                controls, null).continuation().cursor();
        fixture.lucene().index(artifacts("generation-021"), "generation-021");

        AgentNavigationResponse<RankedResult> response = fixture.service().searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls, cursor);

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001");
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.STALE_CURSOR);
    }

    @Test
    void parameterMismatchFallsBackToFirstPageWithDiagnostic() {
        // Feature 131 (FR-003): a cursor replayed with a RESULT-SET-DEFINING difference still resets to
        // page 1 with CURSOR_PARAMETER_MISMATCH. Result-set-defining inputs = query, kindFilter,
        // moduleFilter, minScore, bm25MaxCandidates, and structured QueryFilters. (The page-window
        // controls maxResults/maxResponseSize are NO LONGER in this list — see the separate
        // pageWindowOnlyDifferenceReplaysToNextPageWithoutMismatch test.)
        Fixture fixture = fixture("generation-020");
        RetrievalControls controls = controls(0.0, 1, 32768, 200);
        String cursor = fixture.service().searchArtifactsForAgent("OrderService", "java.class", "orders",
                controls, null).continuation().cursor();

        List<AgentNavigationResponse<RankedResult>> mismatches = List.of(
                fixture.service().searchArtifactsForAgent("InvoiceService", "java.class", "orders",
                        controls, cursor),
                fixture.service().searchArtifactsForAgent("OrderService", null, "orders", controls, cursor),
                fixture.service().searchArtifactsForAgent("OrderService", "java.class", null, controls, cursor),
                fixture.service().searchArtifactsForAgent("OrderService", "java.class", "orders",
                        controls(0.25, 1, 32768, 200), cursor),
                fixture.service().searchArtifactsForAgent("OrderService", "java.class", "orders",
                        controls(0.0, 1, 32768, 10), cursor));

        assertThat(mismatches).allSatisfy(response ->
                assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH));
        // Every mismatch resets to offset 0: the broadening cases that still match Order*  (null kind,
        // null module, smaller bm25 pool) return the FIRST page (OrderService001), proving the saved
        // offset was discarded rather than resumed.
        assertThat(mismatches.get(1).data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001");
        assertThat(mismatches.get(2).data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001");
        assertThat(mismatches.get(4).data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001");
    }

    @Test
    void pageWindowOnlyDifferenceReplaysToNextPageWithoutMismatch() {
        // Feature 131 (FR-001/002, SC-001): a cursor replayed with the SAME result-set-defining inputs
        // but a DIFFERENT page window (maxResults and/or maxResponseSize) MUST advance to the next page
        // and MUST NOT emit CURSOR_PARAMETER_MISMATCH. This is the exact regression behind benchmark
        // rows 096->097 (which differ only in maxResponseSize). The fixture has 3 OrderService artifacts.
        Fixture fixture = fixture("generation-020");
        String cursor = fixture.service().searchArtifactsForAgent("OrderService", "java.class", "orders",
                controls(0.0, 1, 32768, 200), null).continuation().cursor();

        // Different maxResponseSize (32768 -> 1024), same page size: advances to page 2, no mismatch.
        AgentNavigationResponse<RankedResult> differentBudget = fixture.service().searchArtifactsForAgent(
                "OrderService", "java.class", "orders", controls(0.0, 1, 1024, 200), cursor);
        // Different maxResults (1 -> 2), same budget: resumes at the saved offset with a wider window.
        AgentNavigationResponse<RankedResult> differentPageSize = fixture.service().searchArtifactsForAgent(
                "OrderService", "java.class", "orders", controls(0.0, 2, 32768, 200), cursor);

        assertThat(differentBudget.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(differentBudget.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService002");
        assertThat(differentPageSize.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(differentPageSize.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService002", "java.class:com.example.OrderService003");
    }

    private Fixture fixture(String generationId) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts(generationId), generationId);
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        return new Fixture(lucene, service);
    }

    private List<Artifact> artifacts(String generationId) {
        return List.of(
                artifact("java.class:com.example.OrderService001", "OrderService001", 1, generationId),
                artifact("java.class:com.example.OrderService002", "OrderService002", 2, generationId),
                artifact("java.class:com.example.OrderService003", "OrderService003", 3, generationId));
    }

    private Artifact artifact(String id, String name, int line, String generationId) {
        Evidence evidence = new Evidence("cursor-fallback-test", "src/" + name, line, line,
                name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name,
                "summary " + name, "OrderService " + name, evidence.sourcePath() + ":L" + line,
                Map.of(), "cursor-fallback-test", generationId, List.of(evidence));
    }

    private RetrievalControls controls(double minScore, int maxResults, int maxResponseSize, int bm25MaxCandidates) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, 8, 8, bm25MaxCandidates,
                true, Set.of(), Set.of());
    }

    private record Fixture(LuceneArtifactSearch lucene, RetrievalService service) {
    }
}
