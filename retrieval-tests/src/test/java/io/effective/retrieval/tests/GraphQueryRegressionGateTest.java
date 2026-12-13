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
 * Feature 204 (T009 node-set / T014 aggregation, US1+US2) — the deterministic service-direct
 * {@code query_graph} regression gate over {@link GraphQueryFixture}. The constants below were MEASURED
 * once on the indexed fixture (2026-06-12) and pinned; the gate fails the build on empty/non-deterministic
 * /drifted output. The service is the single vocabulary-validation home, so these service-direct calls
 * exercise the SAME rejection/bound paths the MCP tool does.
 *
 * <p><b>Measured fixture graph</b> (11 artifacts):
 * <ul>
 *   <li>kinds: java.class=3, java.field=3, java.method=5</li>
 *   <li>edges: calls=6, declares=8</li>
 *   <li>method calls chain (outgoing): a1 → a2 → b1 → b2 → g1 (linear, acyclic)</li>
 * </ul>
 */
class GraphQueryRegressionGateTest {

    // ---- pinned artifact ids (measured on GraphQueryFixture) ----
    private static final String A1 = "java.method:com.acme.Alpha#a1()";
    private static final String A2 = "java.method:com.acme.Alpha#a2()";
    private static final String B1 = "java.method:com.acme.Beta#b1()";
    private static final String B2 = "java.method:com.acme.Beta#b2()";
    private static final String G1 = "java.method:com.acme.Gamma#g1()";

    // ============================================================
    // US1 — bounded reachable node-set
    // ============================================================

    @Test
    void reachableNodeSetFromA1ViaCallsIsTheLinearMethodChainInDepthIdOrder(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));

        assertThat(ids(result)).containsExactly(A2, B1, B2, G1);
        assertThat(depths(result)).containsExactly(1, 2, 3, 4);
        assertThat(result.buckets()).isEmpty();
        assertThat(result.truncated()).isFalse();
        assertThat(result.expansionCount()).isEqualTo(5); // origin + 4 reachable dequeued
        assertThat(codes(result)).doesNotContain(GraphQueryDiagnosticCodes.TRUNCATED,
                GraphQueryDiagnosticCodes.NO_RESULTS, GraphQueryDiagnosticCodes.CLAMPED);
        // Carries the source location evidence (RC-002).
        GraphNodeRef first = result.nodes().get(0);
        assertThat(first.artifactId()).isEqualTo(A2);
        assertThat(first.kind()).isEqualTo("java.method");
        assertThat(first.module()).isEqualTo("root");
        assertThat(first.sourceLocation()).contains("Alpha.java");
    }

    @Test
    void incomingDirectionFromG1ViaCallsWalksTheChainBackwards(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                G1, Set.of("calls"), Direction.INCOMING, 8, Map.of(), null, 50, 10_000));
        assertThat(ids(result)).containsExactly(B2, B1, A2, A1);
        assertThat(depths(result)).containsExactly(1, 2, 3, 4);
        assertThat(result.expansionCount()).isEqualTo(5);
    }

    @Test
    void bothDirectionFromB1ViaCallsReachesUpstreamAndDownstreamInDepthIdOrder(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                B1, Set.of("calls"), Direction.BOTH, 8, Map.of(), null, 50, 10_000));
        // depth 1: a2 (caller), b2 (callee) — id asc → a2 before b2.
        // depth 2: a1 (caller of a2), g1 (callee of b2) — id asc → a1 before g1.
        assertThat(ids(result)).containsExactly(A2, B2, A1, G1);
        assertThat(depths(result)).containsExactly(1, 1, 2, 2);
    }

    @Test
    void multipleEdgeTypesFollowEitherTypePerHop(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // From class Alpha via {calls, declares} outgoing: declares→{alphaField, beta, a1, a2}, calls→Beta(class).
        // Then Beta(class) → declares{gamma, b1, b2}, calls→Gamma(class); a1→a2(calls already in set); etc.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                "java.class:com.acme.Alpha", Set.of("calls", "declares"), Direction.OUTGOING, 8,
                Map.of(), null, 50, 10_000));
        assertThat(ids(result)).contains(
                "java.class:com.acme.Beta", "java.class:com.acme.Gamma",
                "java.field:com.acme.Alpha#alphaField", "java.field:com.acme.Alpha#beta",
                "java.field:com.acme.Beta#gamma", A1, A2, B1, B2, G1);
        // 10 distinct reachable nodes (3 fields + 5 methods + 2 other classes).
        assertThat(result.nodes()).hasSize(10);
    }

    @Test
    void whereKindJavaMethodNarrowsToExactlyTheMethodNodes(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of("kind", "java.method"), null, 50, 10_000));
        assertThat(ids(result)).containsExactly(A2, B1, B2, G1);
    }

    @Test
    void whereModuleRootMatchesAllAndAnUnmatchedModuleIsHonestZero(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult match = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of("module", "root"), null, 50, 10_000));
        assertThat(ids(match)).containsExactly(A2, B1, B2, G1);

        // module is free-form (NOT registry-validated, FR-007) → a typo is an honest zero whose message echoes it.
        GraphQueryResult typo = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of("module", "nope"), null, 50, 10_000));
        assertThat(typo.nodes()).isEmpty();
        assertThat(codes(typo)).contains(GraphQueryDiagnosticCodes.NO_RESULTS);
        assertThat(noResultsMessage(typo)).contains("nope").contains(A1);
    }

    @Test
    void maxDepthCutEmitsTruncatedBoundDepth(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 2, Map.of(), null, 50, 10_000));
        assertThat(ids(result)).containsExactly(A2, B1);
        assertThat(result.truncated()).isTrue();
        Diagnostic truncated = diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED);
        assertThat(truncated.details()).containsEntry("bound", "depth");
        assertThat(result.expansionCount()).isEqualTo(3); // origin + a2 + b1 dequeued
    }

    @Test
    void limitCutEmitsTruncatedBoundLimitWithExactOmittedCount(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 2, 10_000));
        assertThat(ids(result)).containsExactly(A2, B1);
        assertThat(result.truncated()).isTrue();
        Diagnostic truncated = diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED);
        assertThat(truncated.details()).containsEntry("bound", "limit");
        assertThat(truncated.details()).containsEntry("omittedCount", 2);
    }

    @Test
    void budgetCutEmitsTruncatedBoundBudgetWithExpansionCount(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 2));
        assertThat(ids(result)).containsExactly(A2);
        assertThat(result.truncated()).isTrue();
        Diagnostic truncated = diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED);
        assertThat(truncated.details()).containsEntry("bound", "budget");
        assertThat(truncated.details()).containsEntry("expansionCount", 1);
    }

    @Test
    void boundsAboveCeilingsAreClampedWithClampedDiagnostics(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 1000, Map.of(), null, 5000, 500_000));
        // Clamp does not change THIS small graph's reachable set, but the clamp diagnostics MUST fire.
        assertThat(ids(result)).containsExactly(A2, B1, B2, G1);
        List<Diagnostic> clamps = result.diagnostics().stream()
                .filter(d -> GraphQueryDiagnosticCodes.CLAMPED.equals(d.code())).toList();
        assertThat(clamps).hasSize(3);
        assertThat(clamps).anySatisfy(d -> {
            assertThat(d.details()).containsEntry("parameter", "maxDepth")
                    .containsEntry("requested", 1000).containsEntry("ceiling", 8);
        });
        assertThat(clamps).anySatisfy(d -> assertThat(d.details())
                .containsEntry("parameter", "limit").containsEntry("ceiling", 1000));
        assertThat(clamps).anySatisfy(d -> assertThat(d.details())
                .containsEntry("parameter", "budget").containsEntry("ceiling", 100_000));
    }

    @Test
    void honestZeroOnValidButUnmatchedEdgeTypeIsSuccessNotRejection(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // declares is a valid edge type but a method (a1) has no outgoing declares → honest zero.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("declares"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(result.nodes()).isEmpty();
        assertThat(result.freshness()).isEqualTo("FRESH");
        Diagnostic noResults = diagnostic(result, GraphQueryDiagnosticCodes.NO_RESULTS);
        assertThat(noResults.message()).contains(A1).contains("declares");
        // honest-zero is NOT the loud-reject path.
        assertThat(codes(result)).doesNotContain(GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE);
    }

    @Test
    void serviceDirectVocabularyRejectionsCarryErrorDiagnostics(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);

        // Undeclared edge type → ERROR graph_query.undeclared_edge_type (the SAME path the MCP tool lifts).
        GraphQueryResult badEdge = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("invokes"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(rejectCode(badEdge)).isEqualTo(GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE);
        assertThat(badEdge.nodes()).isEmpty();

        // Unknown declared kind → ERROR graph_query.unknown_kind.
        GraphQueryResult badKind = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of("kind", "java.widget"), null, 50, 10_000));
        assertThat(rejectCode(badKind)).isEqualTo(GraphQueryDiagnosticCodes.UNKNOWN_KIND);

        // Absent artifact → ERROR graph_query.artifact_not_found.
        GraphQueryResult absent = service.queryGraph(new GraphQueryRequest(
                "java.method:com.acme.Nope#x()", Set.of("calls"), Direction.OUTGOING, 8,
                Map.of(), null, 50, 10_000));
        assertThat(rejectCode(absent)).isEqualTo(GraphQueryDiagnosticCodes.ARTIFACT_NOT_FOUND);

        // Blank from without groupBy → ERROR graph_query.invalid_artifact_id.
        GraphQueryResult blank = service.queryGraph(new GraphQueryRequest(
                "  ", Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(rejectCode(blank)).isEqualTo(GraphQueryDiagnosticCodes.INVALID_ARTIFACT_ID);
    }

    @Test
    void declaredButAbsentKindIsHonestZeroNotRejection(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // java.constructor is a DECLARED kind but the corpus has none reachable from a1 via calls → honest zero.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of("kind", "java.constructor"),
                null, 50, 10_000));
        assertThat(result.nodes()).isEmpty();
        assertThat(codes(result)).contains(GraphQueryDiagnosticCodes.NO_RESULTS)
                .doesNotContain(GraphQueryDiagnosticCodes.UNKNOWN_KIND);
    }

    @Test
    void unboundServiceReturnsNotIndexedNotAReject() {
        // A bare facade-default service (no bound snapshot, null vocab registries) hits not-indexed FIRST.
        RetrievalService bare = new RetrievalService();
        GraphQueryResult result = bare.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(result.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(codes(result)).containsExactly(GraphQueryDiagnosticCodes.NOT_INDEXED);
        assertThat(result.nodes()).isEmpty();
    }

    @Test
    void repeatCallsAreByteIdenticalDeterministic(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryRequest request = new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000);
        assertThat(serialize(service.queryGraph(request)))
                .isEqualTo(serialize(service.queryGraph(request)));
    }

    // ============================================================
    // US2 — bounded aggregation
    // ============================================================

    @Test
    void groupByKindWholeGraphMatchesPinnedKindDistributionInCountDescKeyAscOrder(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.KIND, 50, 100_000));
        assertThat(result.nodes()).isEmpty();
        assertThat(buckets(result)).containsExactly(
                bucket("java.method", 5), bucket("java.class", 3), bucket("java.field", 3));
        assertThat(result.expansionCount()).isEqualTo(11); // all artifacts enumerated
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void groupByEdgeTypeWholeGraphCountsDistinctEdgesByType(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 100_000));
        // Feature 492 (T051, R10 expected drift): two references_type links by default.
        assertThat(buckets(result)).containsExactly(bucket("declares", 8), bucket("calls", 6),
                bucket("references_type", 2));
        assertThat(result.expansionCount()).isEqualTo(16); // all edges examined
    }

    @Test
    void groupByEdgeTypeFromScopedNeighborhoodCountsDistinctEdges(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 10_000));
        // a1 reaches a2→b1→b2→g1 via 4 calls edges; no declares out of a method.
        assertThat(buckets(result)).containsExactly(bucket("calls", 4));
        assertThat(result.expansionCount()).isEqualTo(4); // 4 edges examined
    }

    @Test
    void aggregationLimitCutCapsBucketsAndReportsOmittedGroups(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.KIND, 1, 100_000));
        assertThat(buckets(result)).containsExactly(bucket("java.method", 5));
        assertThat(result.truncated()).isTrue();
        Diagnostic truncated = diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED);
        assertThat(truncated.details()).containsEntry("bound", "limit");
        assertThat(truncated.details()).containsEntry("omittedCount", 2); // 3 kinds - 1 = 2 omitted
    }

    @Test
    void groupByKindFromScopedCountsReachableNodesByKind(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), GroupBy.KIND, 50, 10_000));
        // a1 reaches a2,b1,b2,g1 (all java.method) via calls; the origin (a1) is excluded from the set.
        assertThat(buckets(result)).containsExactly(bucket("java.method", 4));
    }

    @Test
    void groupByEdgeTypeWholeGraphWithEdgeTypeFilterCountsOnlyThatType(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of("calls"), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 100_000));
        assertThat(buckets(result)).containsExactly(bucket("calls", 6));
    }

    @Test
    void aggregationBucketsAreByteIdenticalAcrossRepeatCalls(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        GraphQueryRequest request = new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.EDGE_TYPE, 50, 100_000);
        assertThat(serialize(service.queryGraph(request)))
                .isEqualTo(serialize(service.queryGraph(request)));
    }

    @Test
    void wholeGraphAggregationBudgetBoundsNodesEnumerated(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // budget 5 < 11 artifacts → budget truncation on the artifacts() iteration.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                null, Set.of(), Direction.OUTGOING, 8, Map.of(), GroupBy.KIND, 50, 5));
        assertThat(result.truncated()).isTrue();
        Diagnostic truncated = diagnostic(result, GraphQueryDiagnosticCodes.TRUNCATED);
        assertThat(truncated.details()).containsEntry("bound", "budget");
        assertThat(result.expansionCount()).isEqualTo(5); // exactly budget nodes enumerated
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

    private static Diagnostic diagnostic(GraphQueryResult result, String code) {
        return result.diagnostics().stream().filter(d -> code.equals(d.code())).findFirst()
                .orElseThrow(() -> new AssertionError("missing diagnostic " + code + " in " + codes(result)));
    }

    private static String noResultsMessage(GraphQueryResult result) {
        return diagnostic(result, GraphQueryDiagnosticCodes.NO_RESULTS).message();
    }

    /** The single ERROR-severity reject code on a service rejection (vocabulary/selector). */
    private static String rejectCode(GraphQueryResult result) {
        return result.diagnostics().stream()
                .filter(d -> d.severity() == io.effective.retrieval.core.api.model.DiagnosticSeverity.ERROR)
                .map(Diagnostic::code).findFirst()
                .orElseThrow(() -> new AssertionError("no ERROR reject diagnostic in " + codes(result)));
    }

    private static List<String> buckets(GraphQueryResult result) {
        return result.buckets().stream().map(b -> b.key() + "=" + b.count()).toList();
    }

    private static String bucket(String key, long count) {
        return key + "=" + count;
    }

    /** A stable textual serialization of the result for byte-identical determinism assertions. */
    private static String serialize(GraphQueryResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("freshness=").append(result.freshness()).append('\n');
        sb.append("expansionCount=").append(result.expansionCount()).append('\n');
        sb.append("truncated=").append(result.truncated()).append('\n');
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
