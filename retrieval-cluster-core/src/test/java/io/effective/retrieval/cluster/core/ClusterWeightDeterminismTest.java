package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ClusterWeightDeterminismTest {
    private static final String GENERATION = "weight-determinism-430";
    private static final String KIND = "fixture.node";

    @TestFactory
    Stream<DynamicTest> unequalHubsUseStrongestPenaltyRegardlessOfDegreeRoleOrInputOrder() {
        return Stream.of(false, true).flatMap(swap -> Stream.of(false, true).map(reverse ->
                DynamicTest.dynamicTest("swapDegrees=" + swap + ", reverseInputs=" + reverse, () -> {
                    String degreeFour = swap ? "fixture.node:hub-b" : "fixture.node:hub-a";
                    String degreeEight = swap ? "fixture.node:hub-a" : "fixture.node:hub-b";
                    List<List<String>> edges = unequalHubEdges(degreeFour, degreeEight);
                    List<String> ids = new ArrayList<>(rawDegrees(edges).keySet());
                    Map<String, Integer> degrees = rawDegrees(edges);
                    assertEquals(12, degrees.size());
                    assertEquals(4, degrees.get(degreeFour));
                    assertEquals(8, degrees.get(degreeEight));
                    assertEquals(List.of(2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 4, 8),
                            degrees.values().stream().sorted().toList());
                    assertEquals(2, degrees.values().stream().sorted().toList().get(6),
                            "floor(12 * 0.5) selects threshold degree 2 independently of projection");
                    if (reverse) {
                        Collections.reverse(ids);
                        Collections.reverse(edges);
                    }
                    ClusteringGraph graph = project(ids, edges, 0.5, 0.0);
                    assertEquals(Set.of("fixture.node:hub-a", "fixture.node:hub-b"), graph.hubArtifactIds);
                    assertEquals(Set.copyOf(ids), graph.allArtifactIds);
                    assertEquals(degrees, adjacencyDegrees(graph), "No pruning changes fixture degrees");
                    assertAll(
                            () -> assertPair(graph, "fixture.node:hub-a", "fixture.node:hub-b", 0.2),
                            () -> assertPair(graph, degreeFour, "fixture.node:a1", 0.4),
                            () -> assertPair(graph, degreeEight, "fixture.node:b1", 0.2),
                            () -> assertPair(graph, "fixture.node:a1", "fixture.node:a2", 0.8));
                })));
    }

    @Test
    void pruningRunsAfterSymmetricPenaltyAndRetainsEquality() {
        List<List<String>> edges = unequalHubEdges("fixture.node:hub-a", "fixture.node:hub-b");
        List<String> ids = new ArrayList<>(rawDegrees(edges).keySet());
        ClusteringGraph atBoundary = project(ids, edges, 0.5, 0.2);
        ClusteringGraph aboveBoundary = project(ids, edges, 0.5, Math.nextUp(0.2));
        assertPair(atBoundary, "fixture.node:hub-a", "fixture.node:hub-b", 0.2);
        assertFalse(aboveBoundary.adjacency.getOrDefault("fixture.node:hub-a", Map.of()).containsKey("fixture.node:hub-b"));
        assertFalse(aboveBoundary.adjacency.containsKey("fixture.node:hub-b"), "All eight strongest-penalty edges prune");
        assertPair(aboveBoundary, "fixture.node:hub-a", "fixture.node:a1", 0.4);
        assertPair(aboveBoundary, "fixture.node:a1", "fixture.node:a2", 0.8);
        assertEquals(Set.of("fixture.node:hub-a", "fixture.node:hub-b"), aboveBoundary.hubArtifactIds,
                "Hub classification uses degrees before pruning");
        assertEquals(Set.copyOf(ids), aboveBoundary.allArtifactIds);
    }

    @Test
    void oneHubPenaltyFloorsAtPointZeroFiveAndEqualitySurvivesPruning() {
        List<List<String>> edges = new ArrayList<>();
        for (int i = 0; i < 20; i++) edges.add(List.of("fixture.node:hub", "fixture.node:leaf-" + i));
        List<String> ids = new ArrayList<>(rawDegrees(edges).keySet());
        assertEquals(20, rawDegrees(edges).get("fixture.node:hub"));
        assertEquals(1, rawDegrees(edges).values().stream().sorted().toList().get(10));
        ClusteringGraph graph = project(ids, edges, 0.5, 0.05);
        assertEquals(Set.of("fixture.node:hub"), graph.hubArtifactIds);
        assertEquals(rawDegrees(edges), adjacencyDegrees(graph));
        for (int i = 0; i < 20; i++) assertPair(graph, "fixture.node:hub", "fixture.node:leaf-" + i, 0.05);
        assertTrue(project(ids, edges, 0.5, Math.nextUp(0.05)).adjacency.isEmpty());
    }

    @Test
    void equalHubsReceiveOnePenaltyAndNonhubsKeepRawWeight() {
        List<List<String>> edges = List.of(List.of("fixture.node:ha", "fixture.node:hb"), List.of("fixture.node:ha", "fixture.node:a"),
                List.of("fixture.node:ha", "fixture.node:b"), List.of("fixture.node:hb", "fixture.node:c"), List.of("fixture.node:hb", "fixture.node:d"));
        List<String> ids = List.of("fixture.node:ha", "fixture.node:hb", "fixture.node:a", "fixture.node:b", "fixture.node:c", "fixture.node:d");
        assertEquals(List.of(1, 1, 1, 1, 3, 3), rawDegrees(edges).values().stream().sorted().toList());
        ClusteringGraph hubs = project(ids, edges, 0.5, 0.0);
        assertEquals(Set.of("fixture.node:ha", "fixture.node:hb"), hubs.hubArtifactIds);
        assertPair(hubs, "fixture.node:ha", "fixture.node:hb", 0.8 / 3);
        ClusteringGraph noHubs = project(ids, edges, 1.0, 0.0);
        assertTrue(noHubs.hubArtifactIds.isEmpty(), "Degree equal to threshold is not a hub");
        assertPair(noHubs, "fixture.node:ha", "fixture.node:hb", 0.8);
    }

    @Test
    void zeroDegreeThresholdDoesNotClassifyConnectedNodesAsHubs() {
        ClusteringGraph graph = project(List.of("fixture.node:a", "fixture.node:b", "fixture.node:isolated"),
                List.of(List.of("fixture.node:a", "fixture.node:b")), 0.0, 0.0);
        assertTrue(graph.hubArtifactIds.isEmpty());
        assertEquals(Set.of("fixture.node:a", "fixture.node:b", "fixture.node:isolated"), graph.allArtifactIds);
        assertFalse(graph.adjacency.containsKey("fixture.node:isolated"));
        assertPair(graph, "fixture.node:a", "fixture.node:b", 0.8);
    }

    @Test
    void selfLoopCountsOnceAndReversedDuplicatesKeepMaximumOriginalWeight() {
        String hub = "fixture.node:hub", a = "fixture.node:a", b = "fixture.node:b";
        List<List<String>> edges = List.of(List.of(hub, hub), List.of(hub, a), List.of(a, hub),
                List.of(hub, b), List.of(hub, a));
        List<Confidence> confidence = List.of(Confidence.EXACT, Confidence.INFERRED, Confidence.EXACT,
                Confidence.EXACT, Confidence.HEURISTIC);
        assertEquals(Map.of(hub, 3, a, 1, b, 1), rawDegrees(edges));
        ClusteringGraph graph = project(List.of(hub, a, b), edges, 0.5, 0.0, 0.15, confidence);
        assertEquals(Set.of(hub), graph.hubArtifactIds);
        assertEquals(rawDegrees(edges), adjacencyDegrees(graph));
        assertPair(graph, hub, hub, 0.8 / 3);
        assertPair(graph, hub, a, 0.8 / 3);
        assertPair(graph, hub, b, 0.8 / 3);
        List<List<String>> reversedEdges = new ArrayList<>(edges.reversed());
        ClusteringGraph reversed = project(List.of(b, a, hub), reversedEdges, 0.5, 0.0, 0.15,
                confidence.reversed());
        assertEquals(graph.adjacency, reversed.adjacency);
        assertEquals(graph.hubArtifactIds, reversed.hubArtifactIds);
    }

    @Test
    void unownedHighDegreeNeighborIsExcludedFromPercentileAndHubPenalty() {
        String hub = "fixture.node:hub", a = "fixture.node:a", b = "fixture.node:b";
        String c = "fixture.node:c", external = "external.node:x";
        List<List<String>> edges = List.of(List.of(hub, a), List.of(hub, b), List.of(hub, external),
                List.of(external, a), List.of(external, b), List.of(external, c));
        assertEquals(Map.of(hub, 3, a, 2, b, 2, c, 1, external, 4), rawDegrees(edges));
        List<Integer> ownedDegrees = List.of(1, 2, 2, 3);
        assertEquals(2, ownedDegrees.get(2), "Only four owned degrees contribute to the median");
        ClusteringGraph graph = project(List.of(hub, a, b, c, external), edges, 0.5, 0.0);
        assertEquals(Set.of(hub, a, b, c), graph.allArtifactIds);
        assertEquals(Set.of(hub), graph.hubArtifactIds, "Higher-degree external node must not become a hub");
        assertEquals(rawDegrees(edges), adjacencyDegrees(graph));
        assertPair(graph, hub, external, 0.8 * (2.0 / 3));
        assertPair(graph, external, a, 0.8);
        assertPair(graph, external, c, 0.8);
    }

    @Test
    void negativeCrossStackBonusAllowsFloorToRaiseOriginalWeightOnlyOnHubEdges() {
        String hub = "fixture.node:hub", ordinary = "fixture.node:ordinary";
        List<String> ids = List.of(hub, "fixture.other:a", "fixture.other:b", "fixture.other:c",
                "fixture.other:d", ordinary, "fixture.other:ordinary");
        List<List<String>> edges = List.of(List.of(hub, ids.get(1)), List.of(hub, ids.get(2)),
                List.of(hub, ids.get(3)), List.of(hub, ids.get(4)), List.of(ordinary, ids.get(6)));
        assertEquals(List.of(1, 1, 1, 1, 1, 1, 4), rawDegrees(edges).values().stream().sorted().toList());
        double originalWeight = 0.8 - 0.77;
        assertEquals(0.03, originalWeight, 1e-15);
        assertTrue(originalWeight < 0.05);
        ClusteringGraph graph = project(ids, edges, 0.5, 0.0, -0.77,
                Collections.nCopies(edges.size(), Confidence.EXACT));
        assertEquals(Set.of(hub), graph.hubArtifactIds);
        for (int i = 1; i <= 4; i++) assertPair(graph, hub, ids.get(i), 0.05);
        assertPair(graph, ordinary, ids.get(6), originalWeight);
        ClusteringGraph pruned = project(ids, edges, 0.5, 0.05, -0.77,
                Collections.nCopies(edges.size(), Confidence.EXACT));
        assertFalse(pruned.adjacency.containsKey(ordinary), "Nonhub edge stays below the floor and prunes");
        for (int i = 1; i <= 4; i++) assertPair(pruned, hub, ids.get(i), 0.05);
    }

    private static List<List<String>> unequalHubEdges(String degreeFour, String degreeEight) {
        List<List<String>> edges = new ArrayList<>();
        edges.add(List.of(degreeFour, degreeEight));
        for (int i = 1; i <= 3; i++) edges.add(List.of(degreeFour, "fixture.node:a" + i));
        for (int i = 1; i <= 7; i++) edges.add(List.of(degreeEight, "fixture.node:b" + i));
        edges.addAll(List.of(List.of("fixture.node:a1", "fixture.node:a2"), List.of("fixture.node:a3", "fixture.node:b1"),
                List.of("fixture.node:b2", "fixture.node:b3"), List.of("fixture.node:b4", "fixture.node:b5"), List.of("fixture.node:b6", "fixture.node:b7")));
        return edges;
    }

    private static Map<String, Integer> rawDegrees(List<List<String>> edges) {
        Map<String, Set<String>> neighbors = new LinkedHashMap<>();
        for (List<String> edge : edges) {
            neighbors.computeIfAbsent(edge.get(0), ignored -> new LinkedHashSet<>()).add(edge.get(1));
            neighbors.computeIfAbsent(edge.get(1), ignored -> new LinkedHashSet<>()).add(edge.get(0));
        }
        Map<String, Integer> degrees = new LinkedHashMap<>();
        neighbors.forEach((id, adjacent) -> degrees.put(id, adjacent.size()));
        return degrees;
    }

    private static Map<String, Integer> adjacencyDegrees(ClusteringGraph graph) {
        Map<String, Integer> degrees = new LinkedHashMap<>();
        graph.adjacency.forEach((id, adjacent) -> degrees.put(id, adjacent.size()));
        return degrees;
    }

    private static ClusteringGraph project(List<String> ids, List<List<String>> edges,
                                           double percentile, double pruneThreshold) {
        return project(ids, edges, percentile, pruneThreshold, 0.15,
                Collections.nCopies(edges.size(), Confidence.EXACT));
    }

    private static ClusteringGraph project(List<String> ids, List<List<String>> edges,
                                           double percentile, double pruneThreshold, double bonus,
                                           List<Confidence> confidence) {
        Evidence evidence = new Evidence("fixture", "fixture.txt", 1, 1, "", "fixture evidence", Confidence.EXACT);
        List<Artifact> artifacts = ids.stream().map(id -> new Artifact(id, id.substring(0, id.indexOf(':')),
                "fixture", id, id,
                "projection fixture", "", "fixture.txt:1", Map.of(), "fixture", GENERATION,
                List.of(evidence))).toList();
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < edges.size(); i++) {
            List<String> edge = edges.get(i);
            links.add(new Link("edge-" + i, edge.get(0), edge.get(1), "fixture.edge", confidence.get(i),
                    "projection fixture", Map.of(), "fixture", GENERATION, List.of(evidence)));
        }
        ClusteringLinkScope scope = new ClusteringLinkScope(Map.of("fixture.edge", LinkTypeTier.CROSS_STACK),
                Map.of(KIND, "fixture", "fixture.other", "other-plugin"));
        ClusteringConfig config = new ClusteringConfig(true, percentile, pruneThreshold, bonus, 200, 2, 0.3, 0.65);
        return new GraphProjection().project(new GraphSnapshotStore().build(GENERATION, GENERATION, artifacts, links),
                scope, config);
    }

    private static void assertPair(ClusteringGraph graph, String a, String b, double expected) {
        assertAll("symmetric " + a + " / " + b,
                () -> assertEquals(expected, graph.adjacency.getOrDefault(a, Map.of()).get(b)),
                () -> assertEquals(expected, graph.adjacency.getOrDefault(b, Map.of()).get(a)));
    }
}
