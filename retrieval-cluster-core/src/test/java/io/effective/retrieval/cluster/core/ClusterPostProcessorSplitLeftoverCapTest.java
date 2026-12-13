package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.core.api.model.Diagnostic;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 081 (US2) — the {@code splitOversized} leftover remainder is partitioned into
 * ≤ maxClusterSize chunks instead of one uncapped blob (the 23,507-member hairball). The cap is
 * ALWAYS on (independent of {@code dropUnclusteredOrphans}). Sub-minClusterSize leftover chunks
 * then follow the US1 orphan policy.
 *
 * <p>Fixture: a 13-node line, one component, maxClusterSize=5, minClusterSize=3. The pre-081 code
 * would dump the &gt;5 leftover into ONE cluster; the new code caps every chunk at 5.
 */
class ClusterPostProcessorSplitLeftoverCapTest {

    private final ClusterPostProcessor processor = new ClusterPostProcessor();
    // maxClusterSize=5, minClusterSize=3 (8-arg ctor → dropUnclusteredOrphans defaults true)
    private static final ClusteringConfig DROP = new ClusteringConfig(true, 0.98, 0.10, 0.15, 5, 3, 0.30, 0.65);
    private static final ClusteringConfig KEEP = DROP.withDropUnclusteredOrphans(false);

    private static final int N = 13;

    /** One component of N java.class nodes connected in a line b0-b1-...-b(N-1) at weight 0.6. */
    private LineFixture lineFixture() {
        return lineFixture(N);
    }

    private LineFixture lineFixture(int nodeCount) {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        for (int i = 0; i < nodeCount; i++) {
            String id = "b" + i;
            raw.put(id, "big");
            kinds.put(id, "java.class");
        }
        for (int i = 0; i < nodeCount - 1; i++) {
            String a = "b" + i, b = "b" + (i + 1);
            adj.computeIfAbsent(a, k -> new LinkedHashMap<>()).put(b, 0.6);
            adj.computeIfAbsent(b, k -> new LinkedHashMap<>()).put(a, 0.6);
        }
        ClusteringGraph g = new ClusteringGraph(adj, Set.of(), Set.copyOf(raw.keySet()));
        return new LineFixture(raw, kinds, g);
    }

    private record LineFixture(Map<String, String> raw, Map<String, String> kinds, ClusteringGraph graph) {}

    // T013 — no emitted cluster exceeds maxClusterSize (the uncapped hairball is gone)
    @Test
    void leftoverPartitionedUnderMaxClusterSize() {
        LineFixture f = lineFixture();
        ClusterPostProcessor.Result result = processor.process(f.raw(), f.graph(), DROP, f.kinds(), null, "gen");

        assertThat(result.clusters()).isNotEmpty();
        assertThat(result.clusters())
                .allSatisfy(c -> assertThat(c.memberArtifactIds().size()).isLessThanOrEqualTo(5));
        // A >maxClusterSize component must have been split into multiple clusters.
        assertThat(result.clusters().size()).isGreaterThan(1);
    }

    // T015 — the cap is always on, independent of the drop flag
    @Test
    void leftoverCapAppliesWhenDropDisabled() {
        LineFixture f = lineFixture();
        ClusterPostProcessor.Result result = processor.process(f.raw(), f.graph(), KEEP, f.kinds(), null, "gen");

        assertThat(result.clusters())
                .allSatisfy(c -> assertThat(c.memberArtifactIds().size()).isLessThanOrEqualTo(5));
    }

    // T014 — a sub-min leftover chunk is dropped (drop=true) and counted; promoted (drop=false)
    @Test
    void subMinLeftoverChunkDroppedAndCounted() {
        // Twelve members leave a two-member remainder after two five-member chunks.
        LineFixture f = lineFixture(12);
        List<Diagnostic> diags = new ArrayList<>();
        ClusterPostProcessor.Result dropped =
                processor.process(f.raw(), f.graph(), DROP, f.kinds(), null, "gen", diags::add);
        ClusterPostProcessor.Result kept =
                processor.process(f.raw(), f.graph(), KEEP, f.kinds(), null, "gen");

        assertThat(kept.memberships()).hasSize(12);
        assertThat(dropped.memberships()).hasSize(10);
        assertThat(diags).filteredOn(d -> "clustering.orphans_dropped".equals(d.code()))
                .singleElement().satisfies(diagnostic -> assertThat(diagnostic.details())
                        .containsEntry("droppedArtifactCount", 2).containsEntry("droppedComponentCount", 1));
        // Cap still holds under both.
        assertThat(dropped.clusters()).allSatisfy(c -> assertThat(c.memberArtifactIds().size()).isLessThanOrEqualTo(5));
    }

    @Test
    void anchoredStarAccountsForEveryMemberAfterSplitting() {
        ClusterPostProcessor.Result result = splitStar(List.of("id_2", "id_10", "tail"), 0.6, false,
                new ArrayList<>());

        assertThat(result.memberships().values()).extracting(ClusterMembership::artifactId)
                .containsExactlyInAnyOrder("hub", "id_2", "id_10", "tail");
        assertThat(result.clusters()).extracting(cluster -> Set.copyOf(cluster.memberArtifactIds()))
                .containsExactlyInAnyOrder(Set.of("hub", "id_10"), Set.of("id_2"), Set.of("tail"));
        for (ClusterMembership membership : result.memberships().values()) {
            assertThat(result.clusters()).filteredOn(cluster -> cluster.id().equals(membership.primaryClusterId()))
                    .singleElement().satisfies(cluster ->
                            assertThat(cluster.memberArtifactIds()).contains(membership.artifactId()));
        }
    }

    @Test
    void equalWeightsUseLexicographicIdsInEitherAdjacencyOrder() {
        ClusterPostProcessor.Result forward = splitStar(List.of("id_2", "id_10", "tail"), 0.6, false,
                new ArrayList<>());
        ClusterPostProcessor.Result reverse = splitStar(List.of("tail", "id_10", "id_2"), 0.6, false,
                new ArrayList<>());

        assertThat(forward.clusters()).filteredOn(cluster -> cluster.memberArtifactIds().contains("hub"))
                .singleElement().satisfies(cluster -> assertThat(cluster.memberArtifactIds()).containsExactly("hub", "id_10"));
        assertThat(reverse.clusters()).extracting(cluster -> Set.copyOf(cluster.memberArtifactIds()))
                .containsExactlyInAnyOrderElementsOf(forward.clusters().stream()
                        .map(cluster -> Set.copyOf(cluster.memberArtifactIds())).toList());
    }

    @Test
    void strongerEligibleEdgeWinsBeforeArtifactId() {
        ClusterPostProcessor.Result result = splitStar(List.of("id_10", "id_2", "tail"), 0.9, false,
                new ArrayList<>());

        assertThat(result.clusters()).filteredOn(cluster -> cluster.memberArtifactIds().contains("hub"))
                .singleElement().satisfies(cluster -> assertThat(cluster.memberArtifactIds()).containsExactly("hub", "id_2"));
    }

    @Test
    void configuredOrphanDropsAccountForBothSplitSingletons() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        ClusterPostProcessor.Result result = splitStar(List.of("id_10", "id_2", "tail"), 0.6, true, diagnostics);

        assertThat(result.memberships().values()).extracting(ClusterMembership::artifactId)
                .containsExactlyInAnyOrder("hub", "id_10");
        assertThat(diagnostics).filteredOn(diagnostic -> diagnostic.code().equals("clustering.orphans_dropped"))
                .singleElement().satisfies(diagnostic -> assertThat(diagnostic.details())
                        .containsEntry("droppedArtifactCount", 2).containsEntry("droppedComponentCount", 2));
    }

    private ClusterPostProcessor.Result splitStar(
            List<String> adjacencyOrder, double secondWeight, boolean drop, List<Diagnostic> diagnostics) {
        Map<String, String> assignments = new LinkedHashMap<>();
        for (String id : List.of("hub", "id_10", "id_2", "tail")) {
            assignments.put(id, "star");
        }
        Map<String, Double> hubNeighbors = new LinkedHashMap<>();
        Map<String, Map<String, Double>> adjacency = new LinkedHashMap<>();
        for (String leaf : adjacencyOrder) {
            double weight = leaf.equals("id_2") ? secondWeight : 0.6;
            hubNeighbors.put(leaf, weight);
            adjacency.put(leaf, Map.of("hub", weight));
        }
        adjacency.put("hub", hubNeighbors);
        ClusteringGraph graph = new ClusteringGraph(adjacency, Set.of(), assignments.keySet());
        ClusteringConfig config = new ClusteringConfig(true, 0.98, 0.10, 0.15, 2, 2, 0.30, 0.65)
                .withDropUnclusteredOrphans(drop);

        return processor.process(assignments, graph, config, Map.of("hub", "struts.action"),
                null, "gen", diagnostics::add);
    }
}
