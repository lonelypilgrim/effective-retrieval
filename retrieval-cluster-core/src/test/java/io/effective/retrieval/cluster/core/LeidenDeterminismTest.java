package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterRecord;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T011, US2, FR-006/FR-006a/SC-003) — determinism proven against an INDEPENDENTLY
 * reconstructed graph (shuffled artifact-id set + shuffled adjacency insertion order, NOT a second
 * {@code Set.copyOf} of the same order) and across 20 repeats, AND through the full
 * {@link ClusterPostProcessor} pipeline (so the {@code groupByComponent} iteration-order coupling is
 * exercised, not only adapter-map equality).
 */
class LeidenDeterminismTest {

    private static final double GAMMA = 0.01;
    private static final String GEN = "gen-determinism";

    @Test
    void shuffledReconstructionYieldsIdenticalAssignmentMapAndKeyOrder() {
        ClusteringGraph base = LeidenConnectivityInvariantTest.thirtySixNodeFixture();
        ClusteringGraph shuffled = shuffledReconstruction(base, 1234L);

        Map<String, String> a = new LeidenClusterAlgorithm().assignComponents(base, config());
        Map<String, String> b = new LeidenClusterAlgorithm().assignComponents(shuffled, config());

        // exact entry equality
        assertThat(b).isEqualTo(a);
        // identical (sorted) KEY iteration order — not just equal entries
        assertThat(new ArrayList<>(b.keySet())).isEqualTo(new ArrayList<>(a.keySet()));
        // and the keys are in ascending sorted order (FR-006a)
        List<String> sortedKeys = new ArrayList<>(a.keySet());
        List<String> expected = new ArrayList<>(a.keySet());
        Collections.sort(expected);
        assertThat(sortedKeys).isEqualTo(expected);
    }

    @Test
    void twentyRepeatsAreByteIdentical() {
        ClusteringGraph graph = LeidenConnectivityInvariantTest.thirtySixNodeFixture();
        Map<String, String> first = new LeidenClusterAlgorithm().assignComponents(graph, config());
        for (int i = 0; i < 20; i++) {
            Map<String, String> again = new LeidenClusterAlgorithm().assignComponents(graph, config());
            assertThat(again).isEqualTo(first);
            assertThat(new ArrayList<>(again.keySet())).isEqualTo(new ArrayList<>(first.keySet()));
        }
    }

    @Test
    void fullPostPipelineClusterIdsAreIdenticalAcrossReconstruction() {
        ClusteringGraph base = LeidenConnectivityInvariantTest.thirtySixNodeFixture();
        ClusteringGraph shuffled = shuffledReconstruction(base, 99L);

        Map<String, String> clusterIdsBase = postPipelineClusterIds(base);
        Map<String, String> clusterIdsShuffled = postPipelineClusterIds(shuffled);

        assertThat(clusterIdsShuffled)
                .as("post-pipeline cluster IDs must be identical regardless of input graph construction order")
                .isEqualTo(clusterIdsBase);
        // non-trivial: the 6 dense meshes each survive (>= minClusterSize=3) so we really exercised IDs
        assertThat(Set.copyOf(clusterIdsBase.values())).hasSize(6);
    }

    /** Runs the assignment through the full post-processor and returns artifactId -> final clusterId. */
    private static Map<String, String> postPipelineClusterIds(ClusteringGraph graph) {
        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, config());
        Map<String, String> kinds = new HashMap<>();
        for (String id : graph.allArtifactIds) {
            kinds.put(id, "java.class");
        }
        ClusterPostProcessor.Result result =
                new ClusterPostProcessor().process(assignment, graph, config(), kinds, null, GEN);
        Map<String, String> idByArtifact = new TreeMap<>();
        for (ClusterRecord cluster : result.clusters()) {
            for (String member : cluster.memberArtifactIds()) {
                idByArtifact.put(member, cluster.id());
            }
        }
        return idByArtifact;
    }

    private static ClusteringConfig config() {
        return ClusteringConfig.defaults().withAlgorithm("leiden").withGamma(GAMMA).withLeidenSeed(42L);
    }

    /**
     * Builds a brand-new ClusteringGraph whose artifact-id set and adjacency insertion order are
     * randomly shuffled (so the hash-order of the resulting Set.copyOf/Map.copyOf differs from the
     * base), exercising the adapter's own sort rather than relying on a coincidentally-stable order.
     */
    static ClusteringGraph shuffledReconstruction(ClusteringGraph base, long seed) {
        Random random = new Random(seed);

        List<String> ids = new ArrayList<>(base.allArtifactIds);
        Collections.shuffle(ids, random);
        Set<String> shuffledIds = new LinkedHashSet<>(ids);

        List<String> outerKeys = new ArrayList<>(base.adjacency.keySet());
        Collections.shuffle(outerKeys, random);
        Map<String, Map<String, Double>> shuffledAdj = new LinkedHashMap<>();
        for (String key : outerKeys) {
            List<String> innerKeys = new ArrayList<>(base.adjacency.get(key).keySet());
            Collections.shuffle(innerKeys, random);
            Map<String, Double> inner = new LinkedHashMap<>();
            for (String neighbor : innerKeys) {
                inner.put(neighbor, base.adjacency.get(key).get(neighbor));
            }
            shuffledAdj.put(key, inner);
        }
        return new ClusteringGraph(shuffledAdj, Set.of(), shuffledIds);
    }
}
