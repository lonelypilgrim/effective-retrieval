package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T002, SC-005) — WCC parity golden captured BEFORE the Phase 5 selector refactor.
 *
 * <p>This pins the EXACT WCC grouping (canonical sorted member -> sorted-member-set string) for a
 * fixed fixture (two dense groups + a weak cross edge + two isolated singletons). After the step is
 * refactored to select an algorithm (T017), selecting {@code algorithm="wcc"} MUST still reproduce
 * this exact grouping, proving the refactor did not perturb the WCC code path.
 *
 * <p>Grep-audit fact (recorded per the task): the only PRODUCTION consumer of
 * {@code ClusteringConfig.defaults()} is {@code RetrievalRuntimeFactory:59}. Because {@code defaults()}
 * now yields {@code algorithm="leiden"}, this golden pins {@code algorithm="wcc"} explicitly via
 * {@link ClusteringConfig#withAlgorithm(String)} rather than relying on {@code defaults()}.
 */
class WccParityGoldenTest {

    /**
     * The canonical, frozen WCC grouping for {@link #goldenFixture()} under the default thresholds.
     * Keyed by the smallest member of each component; value is the sorted comma-joined member set.
     * Computed once and frozen here so any drift in the WCC path fails this test.
     */
    private static final Map<String, String> GOLDEN = Map.of(
            // dense group 1 (mutually connected at weight 0.6) — the weak 0.10 edge g1c->g2a is below
            // the 0.30 connectivity threshold, so the two dense groups stay separate.
            "g1a", "g1a,g1b,g1c,g1d",
            // dense group 2 (mutually connected at weight 0.6)
            "g2a", "g2a,g2b,g2c",
            // two isolated singletons (no qualifying edge)
            "iso1", "iso1",
            "iso2", "iso2");

    @Test
    void wccGroupingMatchesFrozenGolden() {
        ClusteringGraph graph = goldenFixture();

        Map<String, String> assignment =
                new WCCClusterAlgorithm().assignComponents(graph, ClusteringConfig.defaults().withAlgorithm("wcc"));

        assertThat(canonicalGrouping(assignment))
                .as("WCC grouping must match the pre-refactor golden exactly (SC-005)")
                .isEqualTo(GOLDEN);
    }

    @Test
    void wccProducesExactlyFourComponents() {
        ClusteringGraph graph = goldenFixture();
        Map<String, String> assignment =
                new WCCClusterAlgorithm().assignComponents(graph, ClusteringConfig.defaults().withAlgorithm("wcc"));
        assertThat(new TreeSet<>(assignment.values())).hasSize(4);
    }

    /** Canonicalize an assignment into {smallestMember -> sorted member-set string}. */
    static Map<String, String> canonicalGrouping(Map<String, String> assignment) {
        Map<String, List<String>> byComponent = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : assignment.entrySet()) {
            byComponent.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        }
        Map<String, String> canonical = new TreeMap<>();
        for (List<String> members : byComponent.values()) {
            List<String> sorted = new ArrayList<>(new TreeSet<>(members));
            canonical.put(sorted.get(0), String.join(",", sorted));
        }
        return canonical;
    }

    /** Dense {g1a..g1d} + dense {g2a..g2c} joined by a sub-threshold weak edge + two isolated nodes. */
    static ClusteringGraph goldenFixture() {
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        mesh(adj, new String[] {"g1a", "g1b", "g1c", "g1d"}, 0.6);
        mesh(adj, new String[] {"g2a", "g2b", "g2c"}, 0.6);
        // weak cross edge (0.10 < 0.30 connectivity threshold) must NOT merge the groups
        edge(adj, "g1c", "g2a", 0.10);
        Set<String> all =
                Set.of("g1a", "g1b", "g1c", "g1d", "g2a", "g2b", "g2c", "iso1", "iso2");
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
