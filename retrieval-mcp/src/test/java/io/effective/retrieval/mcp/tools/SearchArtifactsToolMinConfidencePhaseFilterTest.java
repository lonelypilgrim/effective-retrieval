package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 289 (FR-013/FR-014/FR-016 / AC-013/AC-013a): {@code SearchArtifactsTool.handle} parsing of
 * {@code minConfidence}/{@code phaseFilter} — case-insensitive apply, unknown-value fall-back with the
 * two closed diagnostics, and the "drop bad, apply good" MIXED-array rule.
 */
class SearchArtifactsToolMinConfidencePhaseFilterTest {

    @TempDir
    Path projectRoot;

    // ── controls-threading (via a capturing stub) ─────────────────────────────────────────

    @Test
    void minConfidenceCaseInsensitiveSetsTheFloorOnTheEffectiveControls() {
        CapturingRetrievalService service = new CapturingRetrievalService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "minConfidence", "inferred"));

        assertThat(service.lastControls.minConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void phaseFilterArraySetsTheExcludeSetOnTheEffectiveControls() {
        CapturingRetrievalService service = new CapturingRetrievalService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "phaseFilter", List.of("bm25", "graph")));

        assertThat(service.lastControls.phaseFilter())
                .containsExactlyInAnyOrder(MatchPhase.BM25, MatchPhase.GRAPH);
    }

    @Test
    void absentArgsMeanNoFloorEmptyExcludeAndNeitherDiagnostic() {
        CapturingRetrievalService service = new CapturingRetrievalService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of("query", "order"));

        assertThat(service.lastControls.minConfidence()).isNull();
        assertThat(service.lastControls.phaseFilter()).isEmpty();
        assertThat(response.diagnostics()).doesNotContain(
                SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE, SearchDiagnosticCodes.INVALID_PHASE);
    }

    // ── invalid-value fall-back + diagnostics (real RetrievalService — the diagnostic is merged there) ──

    @Test
    void unknownMinConfidenceFallsBackToNoFloorAndRaisesInvalidMinConfidence() {
        RetrievalService service = realService(List.of(artifact("java.class:OrderService", "OrderService")));
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of(
                "query", "OrderService", "minConfidence", "bogus"));

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE);
        // Fall-back (not fail): the query still resolves the artifact with no floor applied.
        assertThat(response.data()).extracting(RankedResult::artifactId).contains("java.class:OrderService");
    }

    @Test
    void mixedValidAndInvalidPhaseArrayDropsBadAppliesGoodExactlyOneCode() {
        RetrievalService service = realService(List.of(
                artifact("java.class:OrderService", "OrderService"),
                bm25Artifact("java.method:com.acme.Auth#authorizeUser()", "authorizeUser",
                        "authorize user lookup OrderService method")));
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> unfiltered = tool.handle(Map.of("query", "OrderService"));
        AgentNavigationResponse<RankedResult> mixed = tool.handle(Map.of(
                "query", "OrderService", "phaseFilter", List.of("bm25", "nope")));
        AgentNavigationResponse<RankedResult> validOnly = tool.handle(Map.of(
                "query", "OrderService", "phaseFilter", List.of("bm25")));

        // Non-vacuous: without the filter, the BM25 tail is genuinely present (proves there is
        // something real for the filter to exclude).
        assertThat(unfiltered.data()).extracting(RankedResult::matchPhase).contains(MatchPhase.BM25);
        assertThat(mixed.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.BM25);
        assertThat(count(mixed.diagnostics(), SearchDiagnosticCodes.INVALID_PHASE)).isEqualTo(1);
        // "drop bad, apply good": bm25 is still excluded (byte-identical data/pageInfo to bm25-only).
        assertThat(mixed.data()).isEqualTo(validOnly.data());
        assertThat(mixed.pageInfo()).isEqualTo(validOnly.pageInfo());
        assertThat(validOnly.diagnostics()).doesNotContain(SearchDiagnosticCodes.INVALID_PHASE);
    }

    @Test
    void multiUnknownPhaseTokensYieldEmptyExcludeAndExactlyOneInvalidPhaseCode() {
        RetrievalService service = realService(List.of(artifact("java.class:OrderService", "OrderService")));
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of(
                "query", "OrderService", "phaseFilter", List.of("nope", "bad")));

        assertThat(count(response.diagnostics(), SearchDiagnosticCodes.INVALID_PHASE)).isEqualTo(1);
        assertThat(response.data()).extracting(RankedResult::artifactId).contains("java.class:OrderService");
    }

    // ── helpers ──

    private static long count(List<String> diagnostics, String code) {
        return diagnostics.stream().filter(code::equals).count();
    }

    private RetrievalService realService(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "gen-289-mcp");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static Artifact artifact(String id, String name) {
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name, "summary " + name,
                name + " fixture text", "src/" + name + ".java:L1", Map.of(), "test", "gen-289-mcp",
                List.of(evidence));
    }

    /** A BM25-tail row: name does NOT equal the query, but searchableText contains it lexically. */
    private static Artifact bm25Artifact(String id, String name, String searchableText) {
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, "java.method", "orders", name, "com.acme." + name, "summary " + name,
                searchableText, "src/" + name + ".java:L1", Map.of(), "test", "gen-289-mcp",
                List.of(evidence));
    }

    private static AgentNavigationResponse<RankedResult> emptyResponse() {
        return new AgentNavigationResponse<>("gen-289-mcp", List.of(), "0 result(s)", List.of(), false, 0,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of()));
    }

    private static final class CapturingRetrievalService extends RetrievalService {
        private final AgentNavigationResponse<RankedResult> response;
        private RetrievalControls lastControls;

        private CapturingRetrievalService(AgentNavigationResponse<RankedResult> response) {
            this.response = response;
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, null, false, false, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls, String cursor) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, false, false, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls, String cursor,
                boolean invalidTestScope) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, invalidTestScope,
                    false, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls, String cursor,
                boolean invalidTestScope, boolean invalidMinConfidence, boolean invalidPhase) {
            this.lastControls = controls;
            return response;
        }
    }
}
