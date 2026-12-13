package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T007, US1, FR-004/SC-001) — every multi-member Leiden cluster MUST be internally
 * connected over the EXACT post-pruning {@code graph.adjacency} the algorithm consumed. The BFS uses
 * that same adjacency (not a pre-pruning graph) so a pruned-but-absent edge cannot trigger a false
 * connectivity failure.
 */
class LeidenConnectivityInvariantTest {

    @Test
    void everyMultiMemberClusterIsInternallyConnected() {
        ClusteringGraph graph = thirtySixNodeFixture();
        ClusteringConfig config = ClusteringConfig.defaults().withAlgorithm("leiden").withGamma(0.0005);

        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, config);

        // group members by cluster key
        Map<String, List<String>> byCluster = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : assignment.entrySet()) {
            byCluster.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        }

        // there must be more than one multi-member cluster, otherwise the invariant is vacuous
        long multiMemberClusters = byCluster.values().stream().filter(m -> m.size() > 1).count();
        assertThat(multiMemberClusters)
                .as("fixture must yield at least two multi-member clusters for a meaningful invariant")
                .isGreaterThanOrEqualTo(2);

        for (Map.Entry<String, List<String>> e : byCluster.entrySet()) {
            List<String> members = e.getValue();
            if (members.size() <= 1) {
                continue;
            }
            assertThat(isConnected(members, graph.adjacency))
                    .as("cluster %s must be internally connected over the post-pruning adjacency", e.getKey())
                    .isTrue();
        }
    }

    /** BFS from members.get(0) over edges restricted to the member set; true iff all reached. */
    private static boolean isConnected(List<String> members, Map<String, Map<String, Double>> adjacency) {
        Set<String> memberSet = new HashSet<>(members);
        Set<String> visited = new HashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        queue.add(members.get(0));
        visited.add(members.get(0));
        while (!queue.isEmpty()) {
            String node = queue.poll();
            for (String neighbor : adjacency.getOrDefault(node, Map.of()).keySet()) {
                if (memberSet.contains(neighbor) && visited.add(neighbor)) {
                    queue.add(neighbor);
                }
            }
        }
        return visited.size() == memberSet.size();
    }

    /** Six dense 6-node meshes joined into a chain by single weak inter-mesh bridges (36 nodes). */
    static ClusteringGraph thirtySixNodeFixture() {
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        Set<String> all = new LinkedHashSet<>();
        String[][] meshes = new String[6][];
        for (int g = 0; g < 6; g++) {
            String[] nodes = new String[6];
            for (int n = 0; n < 6; n++) {
                nodes[n] = "g" + g + "_n" + n;
                all.add(nodes[n]);
            }
            meshes[g] = nodes;
            mesh(adj, nodes, 0.6);
        }
        // weak bridges between consecutive meshes (below the dense weight; Leiden keeps meshes apart)
        for (int g = 0; g < 5; g++) {
            edge(adj, meshes[g][0], meshes[g + 1][0], 0.12);
        }
        return new ClusteringGraph(adj, Set.of(), all);
    }

    private static void mesh(Map<String, Map<String, Double>> adj, String[] nodes, double weight) {
        for (int i = 0; i < nodes.length; i++) {
            for (int j = 0; j < nodes.length; j++) {
                if (i != j) {
                    edge(adj, nodes[i], nodes[j], weight);
                }
            }
        }
    }

    private static void edge(Map<String, Map<String, Double>> adj, String a, String b, double w) {
        adj.computeIfAbsent(a, k -> new LinkedHashMap<>()).put(b, w);
        adj.computeIfAbsent(b, k -> new LinkedHashMap<>()).put(a, w);
    }
}
