package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 — FR-009 / edge-contract guards for {@link LeidenClusterAlgorithm} (Gate 2 C2).
 *
 * <p>Two load-bearing branches that the CWTS spike proved are necessary but which the rest of the
 * suite (all dense-mesh fixtures) never exercised:
 * <ul>
 *   <li>{@code nNodes==0} — the CWTS {@code Network} ctor throws {@code NegativeArraySizeException}
 *       on zero nodes, so the adapter must short-circuit to an empty map (mirroring WCC's {@code Map.of()}).</li>
 *   <li>{@code nNodes>0} with zero edges — every node is its own singleton, no {@code Network} built.</li>
 * </ul>
 */
class LeidenEdgeGuardTest {

    private static ClusteringConfig leidenConfig() {
        return ClusteringConfig.defaults().withAlgorithm("leiden").withLeidenSeed(42L);
    }

    @Test
    void emptyGraphReturnsEmptyAssignment_noThrow() {
        ClusteringGraph empty = new ClusteringGraph(Map.of(), Set.of(), Set.of());

        LeidenClusterAlgorithm.LeidenResult result = new LeidenClusterAlgorithm().run(empty, leidenConfig());

        assertThat(result.assignments()).isEmpty();
        assertThat(result.rawClusterCount()).isZero();
        assertThat(result.isolatedNodeCount()).isZero();
        assertThat(result.iterations()).isZero();
    }

    @Test
    void edgelessNodesEachBecomeOwnSingleton() {
        // three nodes, no adjacency at all
        ClusteringGraph edgeless = new ClusteringGraph(Map.of(), Set.of(), Set.of("alpha", "beta", "gamma"));

        LeidenClusterAlgorithm.LeidenResult result = new LeidenClusterAlgorithm().run(edgeless, leidenConfig());

        // exact: three distinct singleton keys, all namespaced, sorted-id iteration order
        assertThat(result.assignments()).containsOnlyKeys("alpha", "beta", "gamma");
        assertThat(result.assignments().keySet()).containsExactly("alpha", "beta", "gamma"); // sorted order
        assertThat(result.assignments().values()).doesNotHaveDuplicates();
        assertThat(result.assignments().values()).allMatch(v -> v.startsWith("leiden-"));
        assertThat(result.isolatedNodeCount()).isEqualTo(3);
        assertThat(result.rawClusterCount()).isEqualTo(3);
    }

    @Test
    void isolatedNodeAlongsideConnectedPairIsCountedAndSingletonised() {
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        adj.put("c1", new LinkedHashMap<>(Map.of("c2", 0.9)));
        adj.put("c2", new LinkedHashMap<>(Map.of("c1", 0.9)));
        // "lonely" has no incident edge
        ClusteringGraph graph = new ClusteringGraph(adj, Set.of(), Set.of("c1", "c2", "lonely"));

        LeidenClusterAlgorithm.LeidenResult result = new LeidenClusterAlgorithm().run(graph, leidenConfig());

        assertThat(result.isolatedNodeCount()).isEqualTo(1);
        // the lonely node is its own cluster, distinct from the connected pair's cluster
        String lonely = result.assignments().get("lonely");
        assertThat(lonely).startsWith("leiden-");
        assertThat(lonely).isNotEqualTo(result.assignments().get("c1"));
        assertThat(result.assignments()).containsOnlyKeys("c1", "c2", "lonely");
    }
}
