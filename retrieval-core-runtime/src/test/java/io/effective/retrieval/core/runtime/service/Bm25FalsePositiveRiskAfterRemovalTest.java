package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T012 (SC-012), UPDATED by feature 133 to the actionable-suppression contract
 * (pre-public waiver). A genuine {@code searchableText}-only BM25 match whose name/qualifiedName have
 * NO query-token overlap is, by default, SUPPRESSED (negative-control precision) — empty data +
 * {@code retrieval.bm25_suppressed} — and RECOVERED via the {@code includeFuzzyMatches} opt-in, where
 * it returns capped to HEURISTIC with the retained {@code retrieval.bm25_false_positive_risk}
 * advisory. This is the conscious contract, NOT a silent recall regression (133 I-4).
 */
class Bm25FalsePositiveRiskAfterRemovalTest {

    @TempDir
    Path projectRoot;

    @Test
    void searchableTextOnlyBm25MatchIsSuppressedByDefault() {
        // Fixture: artifact whose name/qualifiedName don't contain the query (so PROBE doesn't match),
        // but whose searchableText does — the only path to a match is Lucene's BM25 phase. Under 133
        // this lacks genuine query-token name support and is withheld by default.
        Artifact a = artifact("java.method:com.example.PaymentService.process",
                "process", "transferAmount handleRequest");
        RetrievalService service = indexed(a);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("transferamount", null, null, null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).contains("retrieval.bm25_suppressed");
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_false_positive_risk");
        assertThat(response.diagnostics()).doesNotContain("retrieval.no_results");
    }

    @Test
    void searchableTextOnlyBm25MatchIsRecoveredCappedViaFuzzyOptIn() {
        Artifact a = artifact("java.method:com.example.PaymentService.process",
                "process", "transferAmount handleRequest");
        RetrievalService service = indexed(a);

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "transferamount", null, null,
                RetrievalControls.defaults().withIncludeFuzzyMatches(true), null);

        assertThat(response.data()).singleElement().satisfies(result -> {
            assertThat(result.matchPhase().name()).isEqualTo("BM25");
            // Honest band: the lexical BM25 match is reported HEURISTIC, NOT the artifact's intrinsic EXACT.
            assertThat(result.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        assertThat(response.diagnostics()).contains("retrieval.bm25_false_positive_risk");
        // Aggregate confidence is honest too (capped before fromRankedResults).
        assertThat(response.responseConfidence().highest()).isEqualTo(Confidence.HEURISTIC);
    }

    private RetrievalService indexed(Artifact... artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> list = List.of(artifacts);
        lucene.index(list, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", list, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", list.size(), Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
    }

    @Test
    void bm25DiagnosticDoesNotFireWhenProbeResultsAlsoPresent() {
        // Mixed result set: one PROBE match + one BM25 match. The
        // diagnostic's `allMatch(BM25)` guard at line 858 should be false,
        // so the diagnostic does NOT fire.
        Artifact probeMatch = artifact("java.class:com.example.transferamount",
                "transferamount", "billing module");
        Artifact bm25Match = artifact("java.method:com.example.PaymentService.process",
                "process", "transferAmount handleRequest");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(probeMatch, bm25Match), "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", List.of(probeMatch, bm25Match), List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", 2, Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("transferamount", null, null, null);

        // Diagnostic should NOT fire — at least one non-BM25 result exists.
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_false_positive_risk");
    }

    private static Artifact artifact(String id, String name, String searchableText) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", name,
                id.substring(id.indexOf(':') + 1), "summary " + name,
                searchableText, "src/" + name + ".java", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, "",
                        "fixture", Confidence.EXACT)));
    }
}
