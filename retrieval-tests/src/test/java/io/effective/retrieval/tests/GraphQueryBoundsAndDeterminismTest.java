package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.AggregationBucket;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphNodeRef;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import io.effective.retrieval.core.runtime.service.RetrievalService.GroupBy;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 204 — at-the-boundary coverage for the four bounds + cross-mode byte-identical determinism.
 * Proves each ceiling fires its clamp/truncation diagnostic ONLY when actually exceeded (no off-by-one
 * spurious truncation), the exact clamp values, and that repeat calls produce byte-identical serialized
 * payloads (including diagnostics) for node-set, kind-aggregation, and edge-type-aggregation modes.
 * Constants are MEASURED-then-pinned on {@link GraphQueryFixture} (call chain a1→a2→b1→b2→g1; 4 calls hops).
 */
class GraphQueryBoundsAndDeterminismTest {

    private static final String A1 = "java.method:com.acme.Alpha#a1()";
    private static final String A2 = "java.method:com.acme.Alpha#a2()";
    private static final String B1 = "java.method:com.acme.Beta#b1()";
    private static final String B2 = "java.method:com.acme.Beta#b2()";
    private static final String G1 = "java.method:com.acme.Gamma#g1()";

    // ----- exact-boundary: no spurious truncation when the graph fits exactly -----

    @Test
    void maxDepthExactlyAtTheChainLengthDoesNotTruncate(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // The chain from a1 is exactly 4 hops; maxDepth=4 reaches g1 with NO depth-frontier beyond.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 4, Map.of(), null, 50, 10_000));
        assertThat(ids(result)).containsExactly(A2, B1, B2, G1);
        assertThat(result.truncated()).isFalse();
        assertThat(codes(result)).doesNotContain(GraphQueryDiagnosticCodes.TRUNCATED);
    }

    @Test
    void maxDepthOneShortLeavesADepthFrontierAndTruncates(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 3, Map.of(), null, 50, 10_000));
        assertThat(ids(result)).containsExactly(A2, B1, B2);
        assertThat(diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED).details())
                .containsEntry("bound", "depth");
    }

    @Test
    void limitExactlyAtResultCountDoesNotTruncate(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // Exactly 4 reachable nodes; limit=4 returns all 4 with NO truncation.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 4, 10_000));
        assertThat(ids(result)).containsExactly(A2, B1, B2, G1);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void limitOneReturnsTheSingleNearestNodeAndOmitsThree(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 1, 10_000));
        assertThat(ids(result)).containsExactly(A2);
        assertThat(diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED).details())
                .containsEntry("bound", "limit").containsEntry("omittedCount", 3);
    }

    @Test
    void budgetAboveVisitedCountDoesNotTruncate(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // BFS visits origin + 4 reachable = 5 nodes; budget=6 leaves headroom so the frontier drains fully.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 6));
        assertThat(ids(result)).containsExactly(A2, B1, B2, G1);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void budgetEqualToVisitedCountTruncatesWithBudgetBound(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // budget=5 == visited cap: the result is complete but the visited-cap was reached, so the engine
        // honestly reports a budget truncation (the frontier was not provably drained).
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 5));
        assertThat(diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED).details())
                .containsEntry("bound", "budget");
    }

    // ----- exact clamp values -----

    @Test
    void eachBoundClampsToItsExactCeiling(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 99, Map.of(), null, 99_999, 9_999_999));
        Map<String, Integer> ceilings = Map.of("maxDepth", 8, "limit", 1000, "budget", 100_000);
        for (Map.Entry<String, Integer> entry : ceilings.entrySet()) {
            Diagnostic clamp = result.diagnostics().stream()
                    .filter(d -> GraphQueryDiagnosticCodes.CLAMPED.equals(d.code()))
                    .filter(d -> entry.getKey().equals(d.details().get("parameter")))
                    .findFirst().orElseThrow(() -> new AssertionError("no clamp for " + entry.getKey()));
            assertThat(clamp.details()).containsEntry("ceiling", entry.getValue());
        }
    }

    @Test
    void boundsAtOrBelowCeilingEmitNoClampDiagnostic(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 1000, 100_000));
        assertThat(codes(result)).doesNotContain(GraphQueryDiagnosticCodes.CLAMPED);
    }

    // ----- cross-mode byte-identical determinism (including diagnostics) -----

    @Test
    void nodeSetWithTruncationAndClampIsByteIdenticalAcrossRepeatCalls(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryRequest request = new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 1000, Map.of(), null, 2, 10_000);
        assertThat(serialize(service.queryGraph(request)))
                .isEqualTo(serialize(service.queryGraph(request)));
    }

    @Test
    void kindAndEdgeTypeAggregationAreByteIdenticalAcrossRepeatCalls(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryRequest kind = new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.KIND, 50, 100_000);
        GraphQueryRequest edge = new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 100_000);
        assertThat(serialize(service.queryGraph(kind))).isEqualTo(serialize(service.queryGraph(kind)));
        assertThat(serialize(service.queryGraph(edge))).isEqualTo(serialize(service.queryGraph(edge)));
    }

    // ===== helpers =====

    private static RetrievalService index(Path root) throws IOException {
        GraphQueryFixture.write(root);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        return service;
    }

    private static List<String> ids(GraphQueryResult result) {
        return result.nodes().stream().map(GraphNodeRef::artifactId).toList();
    }

    private static List<String> codes(GraphQueryResult result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static Diagnostic diagnostic(GraphQueryResult result, String code) {
        return result.diagnostics().stream().filter(d -> code.equals(d.code())).findFirst()
                .orElseThrow(() -> new AssertionError("missing diagnostic " + code + " in " + codes(result)));
    }

    private static String serialize(GraphQueryResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("freshness=").append(result.freshness())
                .append(" expansion=").append(result.expansionCount())
                .append(" truncated=").append(result.truncated()).append('\n');
        for (GraphNodeRef node : result.nodes()) {
            sb.append("node ").append(node.depth()).append(' ').append(node.artifactId())
                    .append(' ').append(node.kind()).append(' ').append(node.module())
                    .append(' ').append(node.sourceLocation()).append('\n');
        }
        for (AggregationBucket bucket : result.buckets()) {
            sb.append("bucket ").append(bucket.key()).append(' ').append(bucket.count()).append('\n');
        }
        for (Diagnostic diagnostic : result.diagnostics()) {
            sb.append("diag ").append(diagnostic.code()).append(' ').append(diagnostic.severity())
                    .append(' ').append(diagnostic.message()).append(' ')
                    .append(new java.util.TreeMap<>(diagnostic.details())).append('\n');
        }
        return sb.toString();
    }
}
