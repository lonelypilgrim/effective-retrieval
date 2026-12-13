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
 * Feature 204 — focused semantics coverage for the bounded {@code GraphQueryEngine} (exercised through the
 * service entry point). Complements {@link GraphQueryRegressionGateTest} with the {@code declares}-edge and
 * mixed-direction cases, ordering tie-breaks, bound-precedence corners, and aggregation honest-zero echoes.
 * All constants are MEASURED-then-pinned on {@link GraphQueryFixture} (kinds class=3/field=3/method=5;
 * edges calls=6/declares=8; linear call chain a1→a2→b1→b2→g1).
 */
class GraphQueryEngineSemanticsTest {

    private static final String ALPHA = "java.class:com.acme.Alpha";
    private static final String BETA = "java.class:com.acme.Beta";
    private static final String A1 = "java.method:com.acme.Alpha#a1()";
    private static final String A2 = "java.method:com.acme.Alpha#a2()";
    private static final String B1 = "java.method:com.acme.Beta#b1()";
    private static final String B2 = "java.method:com.acme.Beta#b2()";
    private static final String G1 = "java.method:com.acme.Gamma#g1()";
    private static final String ALPHA_FIELD = "java.field:com.acme.Alpha#alphaField";
    private static final String ALPHA_BETA = "java.field:com.acme.Alpha#beta";

    // ----- declares-edge node set + ordering tie-breaks -----

    @Test
    void declaresFromAlphaClassYieldsItsMembersAtDepthOneInIdOrder(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                ALPHA, Set.of("declares"), Direction.OUTGOING, 1, Map.of(), null, 50, 10_000));
        // Alpha declares: alphaField, beta (fields) + a1, a2 (methods) — all at depth 1, sorted by id asc.
        // id asc: "java.field:...#alphaField" < "java.field:...#beta" < "java.method:...#a1()" < "...#a2()".
        assertThat(ids(result)).containsExactly(ALPHA_FIELD, ALPHA_BETA, A1, A2);
        assertThat(depths(result)).containsExactly(1, 1, 1, 1);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void declaresFromAlphaFilteredToFieldsKindNarrowsToTheTwoFields(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                ALPHA, Set.of("declares"), Direction.OUTGOING, 1, Map.of("kind", "java.field"),
                null, 50, 10_000));
        assertThat(ids(result)).containsExactly(ALPHA_FIELD, ALPHA_BETA);
    }

    @Test
    void incomingDeclaresFromA1FindsItsDeclaringClass(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("declares"), Direction.INCOMING, 8, Map.of(), null, 50, 10_000));
        assertThat(ids(result)).containsExactly(ALPHA);
        assertThat(depths(result)).containsExactly(1);
    }

    // ----- bound precedence corners -----

    @Test
    void limitZeroClampsToDefaultFiftyNotZero(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // limit <= 0 is normalized to the default (50), NOT a zero-result truncation.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 0, 10_000));
        assertThat(ids(result)).containsExactly(A2, B1, B2, G1);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void clampAtCeilingDoesNotAlsoTruncateWhenTheGraphFitsUnderTheClampedBound(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        // maxDepth above ceiling clamps to 8; the 4-hop chain fits → CLAMPED present, TRUNCATED absent.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 99, Map.of(), null, 50, 10_000));
        assertThat(codes(result)).contains(GraphQueryDiagnosticCodes.CLAMPED)
                .doesNotContain(GraphQueryDiagnosticCodes.TRUNCATED);
    }

    @Test
    void budgetOnFromScopedAggregationTruncatesByBudget(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), GroupBy.KIND, 50, 2));
        assertThat(result.truncated()).isTrue();
        assertThat(diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED).details())
                .containsEntry("bound", "budget");
    }

    // ----- aggregation honest-zero + direction -----

    @Test
    void aggregationHonestZeroEchoesTheQueryInNoResults(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // groupBy edge-type from a leaf method (g1) via calls outgoing → no edges → empty buckets honest zero.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                G1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 10_000));
        assertThat(result.buckets()).isEmpty();
        Diagnostic noResults = diagnostic(result, GraphQueryDiagnosticCodes.NO_RESULTS);
        assertThat(noResults.message()).contains(G1).contains("calls");
    }

    @Test
    void bothDirectionEdgeTypeAggregationDedupesEdgesById(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // From b1 via calls in BOTH directions: the b1→b2 and a2→b1 edges are each counted once (by Link.id),
        // and the wider neighborhood reaches a1→a2 and b2→g1 → 4 distinct calls edges.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                B1, Set.of("calls"), Direction.BOTH, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 10_000));
        assertThat(buckets(result)).containsExactly("calls=4");
    }

    // ----- determinism across modes -----

    @Test
    void nodeSetAndAggregationAreEachDeterministicAcrossRepeatCalls(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryRequest nodeSet = new GraphQueryRequest(
                ALPHA, Set.of("declares"), Direction.OUTGOING, 1, Map.of(), null, 50, 10_000);
        GraphQueryRequest kindAgg = new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.KIND, 50, 100_000);
        assertThat(serialize(service.queryGraph(nodeSet))).isEqualTo(serialize(service.queryGraph(nodeSet)));
        assertThat(serialize(service.queryGraph(kindAgg))).isEqualTo(serialize(service.queryGraph(kindAgg)));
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

    private static List<Integer> depths(GraphQueryResult result) {
        return result.nodes().stream().map(GraphNodeRef::depth).toList();
    }

    private static List<String> codes(GraphQueryResult result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static List<String> buckets(GraphQueryResult result) {
        return result.buckets().stream().map(b -> b.key() + "=" + b.count()).toList();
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
