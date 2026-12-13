package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T006, US1, FR-001/FR-004) — Leiden golden co-clustering on two dense groups joined by
 * one weak bridge node. With a pinned γ in the working band: {A,B,C,D} share one cluster, {E,F,G}
 * share another, A != E, and the bridge node X resolves deterministically to one named side.
 */
class LeidenClusterAlgorithmGoldenTest {

    // γ pinned in this small fixture's working band: on this 8-node graph γ ∈ [0.005, 0.1] splits the
    // two dense meshes cleanly while keeping each mesh intact (probed empirically). γ is fixture-size
    // dependent — the corpus default (DEFAULT_GAMMA) is tuned for OpenMRS scale, not 8 nodes.
    private static final double GAMMA = 0.01;

    private static ClusteringConfig leidenConfig() {
        return ClusteringConfig.defaults().withAlgorithm("leiden").withGamma(GAMMA).withLeidenSeed(42L);
    }

    @Test
    void twoDenseGroupsWithWeakBridgeSplitCleanly() {
        ClusteringGraph graph = twoGroupsBridgeFixture();

        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, leidenConfig());

        // {A,B,C,D} co-clustered
        String groupOne = assignment.get("A");
        assertThat(assignment.get("B")).isEqualTo(groupOne);
        assertThat(assignment.get("C")).isEqualTo(groupOne);
        assertThat(assignment.get("D")).isEqualTo(groupOne);

        // {E,F,G} co-clustered
        String groupTwo = assignment.get("E");
        assertThat(assignment.get("F")).isEqualTo(groupTwo);
        assertThat(assignment.get("G")).isEqualTo(groupTwo);

        // the two dense groups are distinct clusters
        assertThat(groupOne).isNotEqualTo(groupTwo);
    }

    @Test
    void bridgeNodeResolvesDeterministicallyToTheDenserSide() {
        ClusteringGraph graph = twoGroupsBridgeFixture();
        ClusterAlgorithmProvider leiden = new LeidenClusterAlgorithm();

        // X is wired with a strong edge to group one (A: 0.6) and a weak edge to group two (E: 0.12);
        // the result must be identical across repeated invocations and land X with {A,B,C,D}.
        String first = leiden.assignComponents(graph, leidenConfig()).get("X");
        String again = leiden.assignComponents(graph, leidenConfig()).get("X");
        assertThat(first).isEqualTo(again);

        Map<String, String> assignment = leiden.assignComponents(graph, leidenConfig());
        assertThat(assignment.get("X")).isEqualTo(assignment.get("A"));
    }

    @Test
    void leidenKeysAreNamespaced() {
        ClusteringGraph graph = twoGroupsBridgeFixture();
        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, leidenConfig());
        assertThat(assignment.values()).allMatch(v -> v.startsWith("leiden-"));
    }

    /** Two dense (weight-0.6 mesh) groups {A,B,C,D} and {E,F,G} + a bridge X tied strongly to A. */
    static ClusteringGraph twoGroupsBridgeFixture() {
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        mesh(adj, new String[] {"A", "B", "C", "D"}, 0.6);
        mesh(adj, new String[] {"E", "F", "G"}, 0.6);
        // bridge node X: strong to group one, weak to group two
        edge(adj, "X", "A", 0.6);
        edge(adj, "X", "E", 0.12);
        Set<String> all = Set.of("A", "B", "C", "D", "E", "F", "G", "X");
        return new ClusteringGraph(adj, Set.of(), all);
    }

    static void mesh(Map<String, Map<String, Double>> adj, String[] nodes, double weight) {
        for (int i = 0; i < nodes.length; i++) {
            for (int j = 0; j < nodes.length; j++) {
                if (i != j) {
                    edge(adj, nodes[i], nodes[j], weight);
                }
            }
        }
    }

    static void edge(Map<String, Map<String, Double>> adj, String a, String b, double w) {
        adj.computeIfAbsent(a, k -> new LinkedHashMap<>()).put(b, w);
        adj.computeIfAbsent(b, k -> new LinkedHashMap<>()).put(a, w);
    }
}
