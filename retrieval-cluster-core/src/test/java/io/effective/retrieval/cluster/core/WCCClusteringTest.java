package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WCCClusteringTest {

    private static ClusteringGraph buildGraph(Map<String, Map<String, Double>> adj, Set<String> allNodes) {
        return new ClusteringGraph(adj, Set.of(), allNodes);
    }

    private static Map<String, Map<String, Double>> symmetricAdj(String[] nodes, double weight) {
        Map<String, Map<String, Double>> adj = new HashMap<>();
        for (int i = 0; i < nodes.length; i++) {
            for (int j = 0; j < nodes.length; j++) {
                if (i != j) {
                    adj.computeIfAbsent(nodes[i], k -> new HashMap<>()).put(nodes[j], weight);
                }
            }
        }
        return adj;
    }

    // Test 1: Two isolated groups → exactly 2 components
    @Test
    void twoIsolatedGroupsProduceTwoComponents() {
        String[] group1 = {"a", "b", "c", "d"};
        String[] group2 = {"e", "f", "g", "h"};

        Map<String, Map<String, Double>> adj = new HashMap<>();
        adj.putAll(symmetricAdj(group1, 0.5));
        adj.putAll(symmetricAdj(group2, 0.5));

        Set<String> allNodes = new HashSet<>();
        for (String s : group1) allNodes.add(s);
        for (String s : group2) allNodes.add(s);

        ClusteringGraph graph = buildGraph(adj, allNodes);
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(graph, ClusteringConfig.defaults());

        // All group1 members should share the same componentId
        String comp1 = result.get("a");
        assertThat(result.get("b")).isEqualTo(comp1);
        assertThat(result.get("c")).isEqualTo(comp1);
        assertThat(result.get("d")).isEqualTo(comp1);

        // All group2 members should share the same componentId
        String comp2 = result.get("e");
        assertThat(result.get("f")).isEqualTo(comp2);
        assertThat(result.get("g")).isEqualTo(comp2);
        assertThat(result.get("h")).isEqualTo(comp2);

        // The two components should be distinct
        assertThat(comp1).isNotEqualTo(comp2);

        // Exactly 2 distinct component IDs
        Set<String> distinctComponents = new HashSet<>(result.values());
        assertEquals(2, distinctComponents.size(), "Should be exactly 2 distinct components");
    }

    // Test 2: Edge below connectivity threshold stays separate
    @Test
    void edgeBelowThresholdDoesNotConnect() {
        // Group 1: a, b, c connected with weight 0.5 (above threshold 0.30)
        Map<String, Map<String, Double>> adj = new HashMap<>();
        adj.putAll(symmetricAdj(new String[]{"a", "b", "c"}, 0.5));
        adj.putAll(symmetricAdj(new String[]{"d", "e", "f"}, 0.5));

        // Add weak cross-group edge (below threshold)
        adj.computeIfAbsent("c", k -> new HashMap<>()).put("d", 0.10);
        adj.computeIfAbsent("d", k -> new HashMap<>()).put("c", 0.10);

        Set<String> allNodes = Set.of("a", "b", "c", "d", "e", "f");
        ClusteringGraph graph = buildGraph(adj, allNodes);
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(graph, ClusteringConfig.defaults());

        String compA = result.get("a");
        String compD = result.get("d");

        // Groups remain separate
        assertThat(result.get("b")).isEqualTo(compA);
        assertThat(result.get("c")).isEqualTo(compA);
        assertThat(result.get("e")).isEqualTo(compD);
        assertThat(result.get("f")).isEqualTo(compD);
        assertThat(compA).isNotEqualTo(compD);

        Set<String> distinctComponents = new HashSet<>(result.values());
        assertEquals(2, distinctComponents.size(), "Weak cross-group edge should not merge groups");
    }

    // Test 3: All nodes connected → single component
    @Test
    void allNodesConnectedProducesSingleComponent() {
        Map<String, Map<String, Double>> adj = new HashMap<>();
        adj.putAll(symmetricAdj(new String[]{"a", "b", "c", "d"}, 0.5));

        Set<String> allNodes = Set.of("a", "b", "c", "d");
        ClusteringGraph graph = buildGraph(adj, allNodes);
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(graph, ClusteringConfig.defaults());

        String comp = result.get("a");
        assertThat(result.get("b")).isEqualTo(comp);
        assertThat(result.get("c")).isEqualTo(comp);
        assertThat(result.get("d")).isEqualTo(comp);

        Set<String> distinct = new HashSet<>(result.values());
        assertEquals(1, distinct.size(), "All connected nodes should form a single component");
    }

    // Test 4: Orphan with weak edge → its own component
    @Test
    void orphanWithOnlyWeakEdgesIsItsOwnComponent() {
        // a,b connected (weight 0.5)
        Map<String, Map<String, Double>> adj = new HashMap<>();
        adj.computeIfAbsent("a", k -> new HashMap<>()).put("b", 0.5);
        adj.computeIfAbsent("b", k -> new HashMap<>()).put("a", 0.5);
        // c,d only connected to each other with weak edge (0.05 < 0.30 threshold)
        adj.computeIfAbsent("c", k -> new HashMap<>()).put("d", 0.05);
        adj.computeIfAbsent("d", k -> new HashMap<>()).put("c", 0.05);

        Set<String> allNodes = Set.of("a", "b", "c", "d");
        ClusteringGraph graph = buildGraph(adj, allNodes);
        Map<String, String> result = new WCCClusterAlgorithm().assignComponents(graph, ClusteringConfig.defaults());

        // a,b form one component
        assertThat(result.get("a")).isEqualTo(result.get("b"));
        // c,d are each separate (since their edge is below threshold)
        assertThat(result.get("c")).isNotEqualTo(result.get("a"));
        assertThat(result.get("d")).isNotEqualTo(result.get("a"));
        assertThat(result.get("c")).isNotEqualTo(result.get("d"));

        Set<String> distinct = new HashSet<>(result.values());
        assertEquals(3, distinct.size(), "Should have: {a,b}, {c}, {d} = 3 components");
    }
}
