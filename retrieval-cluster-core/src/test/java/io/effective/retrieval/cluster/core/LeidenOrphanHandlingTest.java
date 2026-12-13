package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.core.api.model.Diagnostic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T009, US1, FR-012/FR-012a) — Leiden's CPM output produces many small communities,
 * which stresses the orphan post-processing differently than WCC. This drives Leiden's REAL assignment
 * through the REAL {@link ClusterPostProcessor} with {@code dropUnclusteredOrphans=true} then
 * {@code =false}, asserting the exact drop vs promote outcome and that the existing
 * {@code clustering.orphans_dropped} INFO is emitted with the correct dropped count.
 */
class LeidenOrphanHandlingTest {

    // γ pinned high enough to shatter each weak-bridged 2-node pair into its own sub-minClusterSize
    // community; one dense 4-node mesh stays a normal cluster (>= minClusterSize=3).
    private static final double GAMMA = 0.05;
    private static final String GEN = "gen-orphan-test";

    @Test
    void dropTrueLeavesSmallCommunitiesUnclusteredAndReportsTheCount() {
        ClusteringGraph graph = oneDenseMeshPlusThreeOrphanPairs();
        ClusteringConfig config = leidenConfig(true);

        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, config);
        // sanity: the dense mesh forms one community, each orphan pair its own
        assertThat(distinctClusterCount(assignment)).isEqualTo(4);

        List<Diagnostic> diagnostics = new ArrayList<>();
        ClusterPostProcessor.Result result = new ClusterPostProcessor().process(
                assignment, graph, config, kinds(graph), null, GEN, diagnostics::add);

        // the 4-member dense mesh survives as a normal cluster; the three 2-node orphan pairs (6
        // artifacts) have no normal neighbor (weak 0.12 bridges are below the 0.50 merge floor) → dropped.
        assertThat(result.clusters()).hasSize(1);
        assertThat(result.clusters().get(0).memberArtifactIds()).containsExactlyInAnyOrder(
                "m_n0", "m_n1", "m_n2", "m_n3");

        // dropped artifacts get no membership
        Map<String, ClusterMembership> memberships = result.memberships();
        assertThat(memberships.keySet()).containsExactlyInAnyOrder("m_n0", "m_n1", "m_n2", "m_n3");

        // exactly one orphans_dropped INFO reporting 6 dropped artifacts across 3 components
        List<Diagnostic> dropped = diagnostics.stream()
                .filter(d -> "clustering.orphans_dropped".equals(d.code())).toList();
        assertThat(dropped).hasSize(1);
        assertThat(dropped.get(0).details())
                .containsEntry("droppedArtifactCount", 6)
                .containsEntry("droppedComponentCount", 3);
    }

    @Test
    void dropFalsePromotesSmallCommunitiesAsStandaloneClusters() {
        ClusteringGraph graph = oneDenseMeshPlusThreeOrphanPairs();
        ClusteringConfig config = leidenConfig(false);

        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, config);

        List<Diagnostic> diagnostics = new ArrayList<>();
        ClusterPostProcessor.Result result = new ClusterPostProcessor().process(
                assignment, graph, config, kinds(graph), null, GEN, diagnostics::add);

        // dense mesh + three promoted orphan pairs = 4 clusters; every artifact is clustered
        assertThat(result.clusters()).hasSize(4);
        assertThat(result.memberships().keySet()).containsExactlyInAnyOrder(
                "m_n0", "m_n1", "m_n2", "m_n3", "p0_a", "p0_b", "p1_a", "p1_b", "p2_a", "p2_b");

        // no drop diagnostic when promotion is enabled
        assertThat(diagnostics.stream().filter(d -> "clustering.orphans_dropped".equals(d.code())))
                .isEmpty();
    }

    private static ClusteringConfig leidenConfig(boolean dropOrphans) {
        return ClusteringConfig.defaults().withAlgorithm("leiden").withGamma(GAMMA)
                .withDropUnclusteredOrphans(dropOrphans);
    }

    private static int distinctClusterCount(Map<String, String> assignment) {
        return Set.copyOf(assignment.values()).size();
    }

    private static Map<String, String> kinds(ClusteringGraph graph) {
        Map<String, String> kinds = new HashMap<>();
        for (String id : graph.allArtifactIds) {
            kinds.put(id, "java.class");
        }
        return kinds;
    }

    /** One dense 4-node mesh {m_n0..m_n3} + three weakly-bridged 2-node pairs (orphans at γ=0.05). */
    static ClusteringGraph oneDenseMeshPlusThreeOrphanPairs() {
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        Set<String> all = new LinkedHashSet<>();
        String[] mesh = {"m_n0", "m_n1", "m_n2", "m_n3"};
        for (String m : mesh) {
            all.add(m);
        }
        mesh(adj, mesh, 0.6);

        String[][] pairs = {{"p0_a", "p0_b"}, {"p1_a", "p1_b"}, {"p2_a", "p2_b"}};
        for (String[] pair : pairs) {
            all.add(pair[0]);
            all.add(pair[1]);
            edge(adj, pair[0], pair[1], 0.6);
            // weak bridge from each pair to the dense mesh — below the 0.50 orphan-merge floor so the
            // pair cannot attach to the normal cluster (it is dropped/promoted, not merged).
            edge(adj, pair[0], "m_n0", 0.12);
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
