package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WCCClusteringEdgeTest {

    private static ClusteringGraph buildGraph(Map<String, Map<String, Double>> adj,
                                               Set<String> allNodes) {
        return new ClusteringGraph(adj, Set.of(), allNodes);
    }

    // -----------------------------------------------------------------------
    // Test 1: Single artifact with no edges forms its own component
    // -----------------------------------------------------------------------
    @Test
    void singleArtifactNoEdgesFormsOwnComponent() {
        Set<String> allNodes = Set.of("solo");
        Map<String, Map<String, Double>> adj = Map.of();

        ClusteringGraph graph = buildGraph(adj, allNodes);
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(
                graph, ClusteringConfig.defaults());

        assertEquals(1, result.size(), "Should have exactly 1 entry in component map");
        assertNotNull(result.get("solo"), "Component id for 'solo' should not be null");

        Set<String> distinctComponents = new HashSet<>(result.values());
        assertEquals(1, distinctComponents.size(), "Single artifact must form exactly 1 component");
    }

    // -----------------------------------------------------------------------
    // Test 2: Fully connected graph (4 artifacts) forms exactly one component
    // -----------------------------------------------------------------------
    @Test
    void fullyConnectedGraphFormsOneComponent() {
        String[] nodes = {"a", "b", "c", "d"};
        Map<String, Map<String, Double>> adj = new HashMap<>();
        for (String from : nodes) {
            for (String to : nodes) {
                if (!from.equals(to)) {
                    adj.computeIfAbsent(from, k -> new HashMap<>()).put(to, 0.5);
                }
            }
        }

        ClusteringGraph graph = buildGraph(adj, Set.of(nodes));
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(
                graph, ClusteringConfig.defaults());

        assertEquals(4, result.size(), "All 4 nodes should be in the result map");

        Set<String> distinctComponents = new HashSet<>(result.values());
        assertEquals(1, distinctComponents.size(),
                "Fully connected 4-node graph should form exactly 1 component");

        String comp = result.get("a");
        assertEquals(comp, result.get("b"), "b should be in same component as a");
        assertEquals(comp, result.get("c"), "c should be in same component as a");
        assertEquals(comp, result.get("d"), "d should be in same component as a");
    }

    // -----------------------------------------------------------------------
    // Test 3: Two artifacts with edge weight below connectivity threshold → 2 components
    // -----------------------------------------------------------------------
    @Test
    void weakEdgeBelowThresholdDoesNotJoinComponents() {
        // default connectivityThreshold = 0.30; use weight 0.25 (below threshold)
        Map<String, Map<String, Double>> adj = new HashMap<>();
        adj.computeIfAbsent("p", k -> new HashMap<>()).put("q", 0.25);
        adj.computeIfAbsent("q", k -> new HashMap<>()).put("p", 0.25);

        Set<String> allNodes = Set.of("p", "q");
        ClusteringGraph graph = buildGraph(adj, allNodes);
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(
                graph, ClusteringConfig.defaults());

        assertEquals(2, result.size(), "Both artifacts should appear in the component map");

        String compP = result.get("p");
        String compQ = result.get("q");
        assertNotEquals(compP, compQ,
                "Edge weight 0.25 is below connectivityThreshold 0.30 → must form 2 separate components");

        Set<String> distinct = new HashSet<>(result.values());
        assertEquals(2, distinct.size(), "Should be exactly 2 distinct components");
    }

    // -----------------------------------------------------------------------
    // Test 4: Empty graph (no artifacts, no edges) returns empty assignment map
    // -----------------------------------------------------------------------
    @Test
    void emptyGraphReturnsEmptyAssignment() {
        Map<String, Map<String, Double>> adj = Map.of();
        Set<String> allNodes = Set.of();

        ClusteringGraph graph = buildGraph(adj, allNodes);
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(
                graph, ClusteringConfig.defaults());

        assertTrue(result.isEmpty(),
                "Empty graph with no artifacts should produce an empty component assignment map");
    }
}
