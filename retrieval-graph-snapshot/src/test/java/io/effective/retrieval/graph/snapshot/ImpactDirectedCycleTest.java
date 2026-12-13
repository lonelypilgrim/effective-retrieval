package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Feature 413: reconvergence is not a directed cycle; scope and admission precede observation. */
class ImpactDirectedCycleTest {
    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    void diamondRetainsExactLegacyRowsWithoutInventingACycle() {
        GraphSnapshot graph = graph(edge("java.method:B", "java.method:O"), edge("java.method:C", "java.method:O"), edge("java.method:A", "java.method:B"), edge("java.method:A", "java.method:C"));

        ImpactTraversalResult result = traversal.findImpacted(graph, "java.method:O", 5, Set.of("reads"));

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance,
                ImpactHop::linkType, ImpactHop::confidence)
                .containsExactly(tuple("java.method:B", 1, "reads", Confidence.EXACT),
                        tuple("java.method:C", 1, "reads", Confidence.EXACT), tuple("java.method:A", 2, "reads", Confidence.EXACT));
        assertThat(result.cycleDetected()).isFalse();
    }

    @Test
    void parallelRelationsKeepOneDependentAndAreNotACycle() {
        ImpactTraversalResult result = traversal.findImpacted(
                graph(edge("java.method:A", "java.method:O"), edge("java.method:A", "java.method:O", "writes", Map.of())), "java.method:O", 4);

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::linkType)
                .containsExactly(tuple("java.method:A", "reads"));
        assertThat(result.cycleDetected()).isFalse();
    }

    @Test
    void cyclesAcrossBfsBranchesAreStillCycles() {
        ImpactTraversalResult result = traversal.findImpacted(
                graph(edge("java.method:B", "java.method:O"), edge("java.method:C", "java.method:O"), edge("java.method:B", "java.method:C"), edge("java.method:C", "java.method:B")), "java.method:O", 2);

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance)
                .containsExactly(tuple("java.method:B", 1), tuple("java.method:C", 1));
        assertThat(result.cycleDetected()).isTrue();
    }

    @Test
    void aCycleNeedsFirstAdmissionEdgesAsWellAsRevisits() {
        ImpactTraversalResult result = traversal.findImpacted(
                graph(edge("java.method:A", "java.method:O"), edge("java.method:B", "java.method:A"), edge("java.method:A", "java.method:B")), "java.method:O", 3);

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance)
                .containsExactly(tuple("java.method:A", 1), tuple("java.method:B", 2));
        assertThat(result.cycleDetected()).isTrue();
    }

    @Test
    void anOriginSelfLoopHasNoDependentButIsACycle() {
        ImpactTraversalResult result = traversal.findImpacted(graph(edge("java.method:O", "java.method:O")), "java.method:O", 1);
        assertThat(result.hops()).isEmpty();
        assertThat(result.cycleDetected()).isTrue();
    }

    @Test
    void theDepthFrontierCannotSupplyAnUnscannedClosingEdge() {
        GraphSnapshot graph = graph(edge("java.method:B", "java.method:O"), edge("java.method:O", "java.method:B"));
        ImpactTraversalResult shallow = traversal.findImpacted(graph, "java.method:O", 1);
        ImpactTraversalResult deeper = traversal.findImpacted(graph, "java.method:O", 2);
        assertThat(shallow.hops()).isEqualTo(deeper.hops());
        assertThat(shallow.cycleDetected()).isFalse();
        assertThat(deeper.cycleDetected()).isTrue();
    }

    @Test
    void linkScopeAndLexicalPolicyApplyBeforeCycleCapture() {
        GraphSnapshot graph = graph(edge("java.method:B", "java.method:O"), edge("java.method:O", "java.method:B", "lexical.references", Map.of()));
        assertThat(traversal.findImpacted(graph, "java.method:O", 3).cycleDetected()).isFalse();
        assertThat(traversal.findImpacted(graph, "java.method:O", 3, Set.of("reads"), true).cycleDetected()).isFalse();
        assertThat(traversal.findImpacted(graph, "java.method:O", 3, Set.of(), true).cycleDetected()).isTrue();
        assertThat(traversal.findImpacted(graph, "java.method:O", 3,
                Set.of("reads", "lexical.references"), false).cycleDetected()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"invocationForm", "targetResolution"})
    void excludedCallsFacetsCannotCloseACycle(String field) {
        String value = field.equals("invocationForm") ? "method-ref" : "may";
        GraphSnapshot graph = graph(edge("java.method:B", "java.method:O"), edge("java.method:O", "java.method:B", "calls", Map.of(field, value)));
        assertThat(traversal.findImpactedPolymorphic(graph, "java.method:O", 4, 10, Set.of(), false,
                CallsFacetPolicy.defaults()).cycleDetected()).isFalse();
        assertThat(traversal.findImpactedPolymorphic(graph, "java.method:O", 4, 10, Set.of(), false,
                new CallsFacetPolicy(true, true)).cycleDetected()).isTrue();
    }

    @Test
    void aDeniedEndpointCannotCloseACycleButAnAdmittedCycleSurvivesDenial() {
        GraphSnapshot graph = graph(edge("java.method:B", "java.method:O"), edge("java.method:C", "java.method:B"), edge("java.method:B", "java.method:C"));
        ImpactTraversalResult denied = traversal.findImpactedPolymorphic(graph, "java.method:O", 4, 2, Set.of());
        assertThat(denied.hops()).extracting(ImpactHop::artifactId).containsExactly("java.method:B");
        assertThat(denied.nodesVisited()).isEqualTo(2);
        assertThat(denied.budgetExhausted()).isTrue();
        assertThat(denied.cycleDetected()).isFalse();

        // C is denied at O, then B's admitted self-loop must still be examined.
        ImpactTraversalResult retained = traversal.findImpactedPolymorphic(
                graph(edge("java.method:B", "java.method:O"), edge("java.method:C", "java.method:O"), edge("java.method:B", "java.method:B")), "java.method:O", 4, 2, Set.of());
        assertThat(retained.hops()).isEqualTo(denied.hops());
        assertThat(retained.nodesVisited()).isEqualTo(2);
        assertThat(retained.budgetExhausted()).isTrue();
        assertThat(retained.cycleDetected()).isTrue();
    }

    @Test
    void rollupExcludesOriginLoopsButRetainsMemberWalkCyclesAndAttribution() {
        GraphSnapshot graph = graph(edge("java.method:T", "java.method:M", "declares", Map.of()), edge("java.method:M", "java.method:M"),
                edge("java.method:B", "java.method:M"), edge("java.method:C", "java.method:M"), edge("java.method:B", "java.method:C"), edge("java.method:C", "java.method:B"));
        ImpactTraversalResult result = traversal.findImpactedRolledUp(graph, "java.method:T", List.of("java.method:M"),
                3, 20, Set.of(), false, null);
        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::viaMember)
                .containsExactly(tuple("java.method:B", 1, "java.method:M"), tuple("java.method:C", 1, "java.method:M"));
        assertThat(result.cycleDetected()).isTrue();
        assertThat(result.nodesVisited()).isEqualTo(4);
        assertThat(result.budgetExhausted()).isFalse();
        ImpactTraversalResult excluded = traversal.findImpactedRolledUp(
                graph(edge("java.method:T", "java.method:M", "declares", Map.of()), edge("java.method:M", "java.method:M"), edge("java.method:T", "java.method:T")),
                "java.method:T", List.of("java.method:M"), 3, 20, Set.of(), false, null);
        assertThat(excluded.hops()).isEmpty();
        assertThat(excluded.cycleDetected()).isFalse();
    }

    @Test
    void allThreeNodeDirectedGraphsAgreeWithAnIndependentTransitiveClosureOracle() {
        for (int mask = 0; mask < 512; mask++) {
            boolean[][] reach = new boolean[3][3];
            List<Link> links = new ArrayList<>();
            for (int from = 0; from < 3; from++) {
                for (int to = 0; to < 3; to++) {
                    if ((mask & (1 << (3 * from + to))) != 0) {
                        reach[from][to] = true;
                        links.add(edge("java.method:N" + from, "java.method:N" + to));
                    }
                }
            }
            for (int k = 0; k < 3; k++) {
                for (int i = 0; i < 3; i++) {
                    for (int j = 0; j < 3; j++) {
                        reach[i][j] |= reach[i][k] && reach[k][j];
                    }
                }
            }
            boolean cycle = false;
            for (int n = 0; n < 3; n++) {
                cycle |= (n == 0 || reach[n][0]) && reach[n][n];
            }
            assertThat(traversal.findImpacted(graph(links.toArray(Link[]::new)), "java.method:N0", 4).cycleDetected())
                    .as("directed adjacency bitmask %s", mask).isEqualTo(cycle);
        }
    }

    @Test
    void longAcyclicChainsDoNotRequireRecursiveCycleChecking() {
        Link[] links = IntStream.range(1, 6000).mapToObj(i -> edge("java.method:N" + i, "java.method:N" + (i - 1)))
                .toArray(Link[]::new);
        ImpactTraversalResult result = traversal.findImpacted(graph(links), "java.method:N0", 6000);
        assertThat(result.hops()).hasSize(5999);
        assertThat(result.hops().getLast().artifactId()).isEqualTo("java.method:N5999");
        assertThat(result.hops().getLast().hopDistance()).isEqualTo(5999);
        assertThat(result.cycleDetected()).isFalse();
    }

    private static GraphSnapshot graph(Link... links) {
        List<Artifact> artifacts = java.util.Arrays.stream(links)
                .flatMap(l -> java.util.stream.Stream.of(l.sourceId(), l.targetId())).distinct()
                .map(MigrationFixtures::artifact).toList();
        return new GraphSnapshotStore().build("g", "g", artifacts, List.of(links));
    }

    private static Link edge(String from, String to) {
        return edge(from, to, "reads", Map.of());
    }

    private static Link edge(String from, String to, String type, Map<String, Object> fields) {
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT,
                "fixture", fields, "test", "g", List.of(new Evidence("test", "src/Graph.java",
                        1, 1, from + " -> " + to, "fixture", Confidence.EXACT)));
    }
}
