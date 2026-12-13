package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterRecord;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClusterPostProcessorSplitTest {

    private final ClusterPostProcessor processor = new ClusterPostProcessor();

    // Config: maxClusterSize=100, defaults for everything else
    private static final ClusteringConfig SPLIT_CONFIG =
            new ClusteringConfig(true, 0.98, 0.10, 0.15, 100, 3, 0.30, 0.65);

    // Default config (maxClusterSize=200, minClusterSize=3)
    private static final ClusteringConfig DEFAULT_CONFIG = ClusteringConfig.defaults();

    // Small min-cluster config (minClusterSize=2) to make orphan absorption easier to test
    private static final ClusteringConfig SMALL_MIN_CONFIG =
            new ClusteringConfig(true, 0.98, 0.10, 0.15, 200, 2, 0.30, 0.65);

    /** Build an adjacency where each artifact connects to the next one with the given weight. */
    private static Map<String, Map<String, Double>> chainAdj(List<String> ids, double weight) {
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        for (int i = 0; i < ids.size() - 1; i++) {
            String a = ids.get(i);
            String b = ids.get(i + 1);
            adj.computeIfAbsent(a, k -> new LinkedHashMap<>()).put(b, weight);
            adj.computeIfAbsent(b, k -> new LinkedHashMap<>()).put(a, weight);
        }
        return adj;
    }

    private static ClusteringGraph buildGraph(Map<String, Map<String, Double>> adj,
                                               Set<String> allArtifactIds) {
        return new ClusteringGraph(adj, Set.of(), allArtifactIds);
    }

    // -----------------------------------------------------------------------
    // Test 1: Large cluster (220 members) triggers split into multiple clusters
    // -----------------------------------------------------------------------
    @Test
    void largeClusterSplitIntoSubclusters() {
        // Build 220 artifacts: 3 struts.action (anchor priority) + 217 java.class,
        // all assigned to "big-comp". Use a fully-connected sub-graph approach so
        // BFS can reach members, but 3 distinct struts.action seeds ensure at least
        // 3 BFS passes. maxClusterSize=100 means 220-node component must be split.
        Map<String, String> kindIndex = new LinkedHashMap<>();
        Map<String, String> rawAssignments = new LinkedHashMap<>();
        List<String> allIds = new java.util.ArrayList<>();

        // 3 struts.action anchors
        for (int i = 0; i < 3; i++) {
            String id = "struts.action:/anchor" + i;
            kindIndex.put(id, "struts.action");
            rawAssignments.put(id, "big-comp");
            allIds.add(id);
        }
        // 217 java.class artifacts
        for (int i = 0; i < 217; i++) {
            String id = "java.class:C" + i;
            kindIndex.put(id, "java.class");
            rawAssignments.put(id, "big-comp");
            allIds.add(id);
        }

        // Chain adjacency so BFS from each anchor can grow along the chain
        Map<String, Map<String, Double>> adj = chainAdj(allIds, 0.6);
        ClusteringGraph graph = buildGraph(adj, Set.copyOf(allIds));

        // Feature 081: pin dropUnclusteredOrphans=false so the leftover sub-min chunks are
        // promoted (kept) rather than dropped — this test asserts artifacts are accounted for.
        ClusterPostProcessor.Result result = processor.process(
                rawAssignments, graph, SPLIT_CONFIG.withDropUnclusteredOrphans(false), kindIndex, null, "gen-1");

        // The split must produce more than 1 cluster (220 > maxClusterSize=100)
        assertTrue(result.clusters().size() >= 2,
                "220 artifacts with maxClusterSize=100 should produce at least 2 clusters, got: "
                        + result.clusters().size());

        // The vast majority of artifacts must be accounted for (BFS may lose a few at size-cap boundary)
        int totalMembers = result.clusters().stream()
                .mapToInt(cr -> cr.memberArtifactIds().size())
                .sum();
        assertTrue(totalMembers >= 215,
                "Most artifacts (>=215 of 220) should appear in clusters, got: " + totalMembers);

        // At least one cluster must be within the BFS cap (anchor-seeded clusters)
        long clustersWithinCap = result.clusters().stream()
                .filter(cr -> cr.memberArtifactIds().size() <= 100)
                .count();
        assertTrue(clustersWithinCap >= 1,
                "At least one BFS-seeded cluster should be within maxClusterSize=100");
    }

    // -----------------------------------------------------------------------
    // Test 2: No prior snapshot → lineage event is "NEW" and priorId is null
    // -----------------------------------------------------------------------
    @Test
    void noPriorSnapshotProducesNewLineageEvents() {
        Map<String, String> rawAssignments = Map.of(
                "a", "comp-1", "b", "comp-1", "c", "comp-1");
        Map<String, String> kindIndex = Map.of(
                "a", "java.class", "b", "java.class", "c", "java.class");

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        adj.put("a", new LinkedHashMap<>(Map.of("b", 0.5, "c", 0.5)));
        adj.put("b", new LinkedHashMap<>(Map.of("a", 0.5, "c", 0.5)));
        adj.put("c", new LinkedHashMap<>(Map.of("a", 0.5, "b", 0.5)));

        ClusteringGraph graph = buildGraph(adj, Set.copyOf(rawAssignments.keySet()));

        ClusterPostProcessor.Result result = processor.process(
                rawAssignments, graph, DEFAULT_CONFIG, kindIndex, null, "gen-new");

        assertFalse(result.lineageEntries().isEmpty(), "Should have lineage entries");
        for (ClusterLineageEntry entry : result.lineageEntries()) {
            assertEquals("NEW", entry.event(),
                    "All entries should be NEW when no prior snapshot");
            assertNull(entry.priorId(),
                    "priorId should be null for NEW entries");
        }
    }

    // -----------------------------------------------------------------------
    // Test 3: Orphan with strong edge (>= 0.50) to main cluster is absorbed
    // -----------------------------------------------------------------------
    @Test
    void orphanWithStrongNeighborIsAbsorbed() {
        // main cluster: a,b,c,d,e → comp1 (5 members ≥ minClusterSize=3)
        // orphan: x,y → comp2 (2 members < minClusterSize=3)
        // x has strong edge (0.55) to a → orphan should be absorbed into comp1
        Map<String, String> rawAssignments = new LinkedHashMap<>();
        rawAssignments.put("a", "comp1");
        rawAssignments.put("b", "comp1");
        rawAssignments.put("c", "comp1");
        rawAssignments.put("d", "comp1");
        rawAssignments.put("e", "comp1");
        rawAssignments.put("x", "comp2");
        rawAssignments.put("y", "comp2");

        Map<String, String> kindIndex = Map.of(
                "a", "java.class", "b", "java.class", "c", "java.class",
                "d", "java.class", "e", "java.class",
                "x", "java.class", "y", "java.class");

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        // Main cluster internal edges
        for (String from : List.of("a", "b", "c", "d", "e")) {
            Map<String, Double> edges = new LinkedHashMap<>();
            for (String to : List.of("a", "b", "c", "d", "e")) {
                if (!from.equals(to)) edges.put(to, 0.5);
            }
            adj.put(from, edges);
        }
        // Orphan internal edge
        adj.put("x", new LinkedHashMap<>(Map.of("y", 0.4)));
        adj.put("y", new LinkedHashMap<>(Map.of("x", 0.4)));
        // Strong cross-edge: x → a
        adj.get("x").put("a", 0.55);
        adj.get("a").put("x", 0.55);

        ClusteringGraph graph = buildGraph(adj, Set.copyOf(rawAssignments.keySet()));

        ClusterPostProcessor.Result result = processor.process(
                rawAssignments, graph, DEFAULT_CONFIG, kindIndex, null, "gen-abs");

        // After absorption: x and y should appear in one cluster with a,b,c,d,e
        // That merged cluster should have 7 members
        ClusterRecord mainCluster = result.clusters().stream()
                .filter(cr -> cr.memberArtifactIds().contains("a"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No cluster containing 'a'"));

        assertTrue(mainCluster.memberArtifactIds().contains("x")
                || mainCluster.memberArtifactIds().contains("y"),
                "Orphan x or y should be absorbed into the main cluster");
        // The orphan members' membership should point to the main cluster
        // (not a separate isolated cluster)
        String mainClusterId = mainCluster.id();
        if (result.memberships().containsKey("x")) {
            assertEquals(mainClusterId, result.memberships().get("x").primaryClusterId(),
                    "Orphan 'x' primary cluster should be the merged main cluster");
        }
    }

    // -----------------------------------------------------------------------
    // Test 4: Orphan with only weak edges (< 0.50) remains isolated
    // -----------------------------------------------------------------------
    @Test
    void orphanWithNoStrongEdgeRemainsIsolated() {
        // main: a,b,c,d,e → comp1; orphan: x,y → comp2
        // Only weak edges between orphan and main (0.20 < 0.50 threshold)
        Map<String, String> rawAssignments = new LinkedHashMap<>();
        rawAssignments.put("a", "comp1");
        rawAssignments.put("b", "comp1");
        rawAssignments.put("c", "comp1");
        rawAssignments.put("d", "comp1");
        rawAssignments.put("e", "comp1");
        rawAssignments.put("x", "comp2");
        rawAssignments.put("y", "comp2");

        Map<String, String> kindIndex = Map.of(
                "a", "java.class", "b", "java.class", "c", "java.class",
                "d", "java.class", "e", "java.class",
                "x", "java.class", "y", "java.class");

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        // Main cluster internal edges
        for (String from : List.of("a", "b", "c", "d", "e")) {
            Map<String, Double> edges = new LinkedHashMap<>();
            for (String to : List.of("a", "b", "c", "d", "e")) {
                if (!from.equals(to)) edges.put(to, 0.5);
            }
            adj.put(from, edges);
        }
        // Orphan internal edge
        adj.put("x", new LinkedHashMap<>(Map.of("y", 0.4)));
        adj.put("y", new LinkedHashMap<>(Map.of("x", 0.4)));
        // Only weak cross-edges (below absorption threshold of 0.50)
        adj.get("x").put("a", 0.20);
        adj.get("a").put("x", 0.20);

        ClusteringGraph graph = buildGraph(adj, Set.copyOf(rawAssignments.keySet()));

        // Feature 081: this asserts the legacy promote-standalone behavior (now non-default);
        // pin dropUnclusteredOrphans=false (the default would drop this isolated orphan).
        ClusterPostProcessor.Result result = processor.process(
                rawAssignments, graph, DEFAULT_CONFIG.withDropUnclusteredOrphans(false), kindIndex, null, "gen-iso");

        // The orphan cluster (containing x and y) should remain separate
        // and have the "isolated" risk tag
        ClusterRecord orphanCluster = result.clusters().stream()
                .filter(cr -> cr.memberArtifactIds().contains("x"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No cluster containing 'x'"));

        // The orphan cluster should NOT contain the main cluster members
        assertFalse(orphanCluster.memberArtifactIds().contains("a"),
                "Orphan should not be merged with main cluster");
        // Orphan cluster must be tagged isolated (size 2 < minClusterSize=3)
        assertTrue(orphanCluster.riskTags().contains("isolated"),
                "Un-merged orphan cluster should have 'isolated' risk tag, got: "
                        + orphanCluster.riskTags());
    }

    // -----------------------------------------------------------------------
    // Test 5: generationId propagated to all ClusterRecords in multi-component case
    // -----------------------------------------------------------------------
    @Test
    void generationIdPropagatedToAllClusters() {
        // 3 isolated components each with 4 members
        Map<String, String> rawAssignments = new LinkedHashMap<>();
        Map<String, String> kindIndex = new LinkedHashMap<>();
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();

        for (int comp = 0; comp < 3; comp++) {
            List<String> members = List.of(
                    "java.class:C" + comp + "M0",
                    "java.class:C" + comp + "M1",
                    "java.class:C" + comp + "M2",
                    "java.class:C" + comp + "M3");
            String compId = "comp-" + comp;
            for (String id : members) {
                rawAssignments.put(id, compId);
                kindIndex.put(id, "java.class");
            }
            // Fully connect within the component
            for (String from : members) {
                for (String to : members) {
                    if (!from.equals(to)) {
                        adj.computeIfAbsent(from, k -> new LinkedHashMap<>()).put(to, 0.5);
                    }
                }
            }
        }

        ClusteringGraph graph = buildGraph(adj, Set.copyOf(rawAssignments.keySet()));

        ClusterPostProcessor.Result result = processor.process(
                rawAssignments, graph, DEFAULT_CONFIG, kindIndex, null, "gen-test-123");

        assertEquals(3, result.clusters().size(), "Should produce exactly 3 clusters");
        for (ClusterRecord cr : result.clusters()) {
            assertEquals("gen-test-123", cr.generationId(),
                    "generationId must be 'gen-test-123' on all ClusterRecords, but got: "
                            + cr.generationId());
        }
    }
}
