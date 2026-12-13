package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClusterPostProcessorTest {

    private final ClusterPostProcessor processor = new ClusterPostProcessor();

    // minClusterSize=3 for most tests
    private static final ClusteringConfig DEFAULT_CONFIG = ClusteringConfig.defaults();
    // minClusterSize=2 for bridge test
    private static final ClusteringConfig SMALL_MIN_CONFIG =
            new ClusteringConfig(true, 0.98, 0.10, 0.15, 200, 2, 0.30, 0.65);

    /** Build a ClusteringGraph with the given adjacency (hub and allArtifacts sets computed from keys). */
    private ClusteringGraph buildGraph(Map<String, Map<String, Double>> adjacency) {
        return new ClusteringGraph(adjacency, Set.of(), Set.copyOf(adjacency.keySet()));
    }

    /** Build a ClusteringGraph that also declares all listed artifact IDs even if they have no edges. */
    private ClusteringGraph buildGraph(Map<String, Map<String, Double>> adjacency, Set<String> allArtifactIds) {
        return new ClusteringGraph(adjacency, Set.of(), allArtifactIds);
    }

    // -----------------------------------------------------------------------
    // Test 1: Simple two-cluster assignment
    // -----------------------------------------------------------------------
    @Test
    void simpleTwoClusterAssignment() {
        // 6 artifacts: a,b,c → comp-1; d,e,f → comp-2
        Map<String, String> rawAssignments = Map.of(
            "a", "comp-1", "b", "comp-1", "c", "comp-1",
            "d", "comp-2", "e", "comp-2", "f", "comp-2"
        );

        Map<String, String> kindIndex = Map.of(
            "a", "java.class", "b", "java.class", "c", "java.class",
            "d", "java.class", "e", "java.class", "f", "java.class"
        );

        // Within-group edges weight 0.5; no cross-group edges
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        for (String from : List.of("a", "b", "c")) {
            Map<String, Double> edges = new LinkedHashMap<>();
            for (String to : List.of("a", "b", "c")) {
                if (!from.equals(to)) edges.put(to, 0.5);
            }
            adj.put(from, edges);
        }
        for (String from : List.of("d", "e", "f")) {
            Map<String, Double> edges = new LinkedHashMap<>();
            for (String to : List.of("d", "e", "f")) {
                if (!from.equals(to)) edges.put(to, 0.5);
            }
            adj.put(from, edges);
        }

        ClusteringGraph graph = buildGraph(adj);
        ClusterPostProcessor.Result result = processor.process(
            rawAssignments, graph, DEFAULT_CONFIG, kindIndex, null, null
        );

        // 2 ClusterRecords
        assertEquals(2, result.clusters().size(), "Should have exactly 2 clusters");
        // Each cluster has 3 members
        for (ClusterRecord cr : result.clusters()) {
            assertEquals(3, cr.memberArtifactIds().size(),
                "Each cluster should have 3 members, got: " + cr.memberArtifactIds());
        }
        // All 6 artifacts appear in memberships
        assertEquals(6, result.memberships().size(), "All 6 artifacts should have memberships");
        assertTrue(result.memberships().containsKey("a"));
        assertTrue(result.memberships().containsKey("b"));
        assertTrue(result.memberships().containsKey("c"));
        assertTrue(result.memberships().containsKey("d"));
        assertTrue(result.memberships().containsKey("e"));
        assertTrue(result.memberships().containsKey("f"));
    }

    // -----------------------------------------------------------------------
    // Test 2: Orphan cluster gets "isolated" risk tag
    // -----------------------------------------------------------------------
    @Test
    void orphanClusterGetsIsolatedTag() {
        // 5 artifacts: a,b,c → comp1 (3 = normal); d,e → comp2 (2 < minClusterSize=3 → orphan)
        // No strong cross-group edges, so orphan stays isolated.
        // Feature 081: this asserts the legacy promote-standalone behavior, which is now the
        // NON-default; pin dropUnclusteredOrphans=false (default now drops such orphans).
        Map<String, String> rawAssignments = Map.of(
            "a", "comp1", "b", "comp1", "c", "comp1",
            "d", "comp2", "e", "comp2"
        );

        Map<String, String> kindIndex = Map.of(
            "a", "java.class", "b", "java.class", "c", "java.class",
            "d", "java.class", "e", "java.class"
        );

        // Within-group edges, no strong cross edges (all < 0.50)
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        adj.put("a", new LinkedHashMap<>(Map.of("b", 0.5, "c", 0.5)));
        adj.put("b", new LinkedHashMap<>(Map.of("a", 0.5, "c", 0.5)));
        adj.put("c", new LinkedHashMap<>(Map.of("a", 0.5, "b", 0.5)));
        adj.put("d", new LinkedHashMap<>(Map.of("e", 0.4)));
        adj.put("e", new LinkedHashMap<>(Map.of("d", 0.4)));

        ClusteringGraph graph = buildGraph(adj);
        ClusterPostProcessor.Result result = processor.process(
            rawAssignments, graph, DEFAULT_CONFIG.withDropUnclusteredOrphans(false), kindIndex, null, null
        );

        // Find the 2-member cluster (comp2 orphan, not merged — cross edges < 0.50)
        ClusterRecord orphanCluster = result.clusters().stream()
            .filter(cr -> cr.memberArtifactIds().size() == 2)
            .findFirst()
            .orElse(null);

        assertNotNull(orphanCluster, "Should have a cluster with 2 members (orphan not merged)");
        assertTrue(orphanCluster.riskTags().contains("isolated"),
            "Orphan cluster should have 'isolated' risk tag, got: " + orphanCluster.riskTags());
    }

    // -----------------------------------------------------------------------
    // Test 3: Bridge artifact detected
    // -----------------------------------------------------------------------
    @Test
    void bridgeArtifactDetected() {
        // 4 artifacts: a,b (comp1), c,d (comp2); minClusterSize=2
        // adjacency: a↔b=0.7, c↔d=0.7, a↔c=0.6 (bridge edge)
        Map<String, String> rawAssignments = Map.of(
            "a", "comp1", "b", "comp1",
            "c", "comp2", "d", "comp2"
        );

        Map<String, String> kindIndex = Map.of(
            "a", "java.class", "b", "java.class",
            "c", "java.class", "d", "java.class"
        );

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        adj.put("a", new LinkedHashMap<>(Map.of("b", 0.7, "c", 0.6)));
        adj.put("b", new LinkedHashMap<>(Map.of("a", 0.7)));
        adj.put("c", new LinkedHashMap<>(Map.of("d", 0.7, "a", 0.6)));
        adj.put("d", new LinkedHashMap<>(Map.of("c", 0.7)));

        ClusteringGraph graph = buildGraph(adj);
        ClusterPostProcessor.Result result = processor.process(
            rawAssignments, graph, SMALL_MIN_CONFIG, kindIndex, null, null
        );

        assertEquals(2, result.clusters().size(), "Should have 2 clusters");

        // Find comp1's cluster (contains 'a')
        ClusterRecord comp1 = result.clusters().stream()
            .filter(cr -> cr.memberArtifactIds().contains("a"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No cluster containing 'a'"));

        // Artifact 'a' has edge to 'c' (weight=0.6 ≥ 0.50) which is in comp2 → bridge
        ClusterMembership memberA = result.memberships().get("a");
        assertNotNull(memberA, "Membership for 'a' should exist");
        assertFalse(memberA.secondaryClusterIds().isEmpty(),
            "'a' should have non-empty secondaryClusterIds (bridge)");

        // comp1's ClusterRecord should have 'a' in bridgeArtifactIds
        assertTrue(comp1.bridgeArtifactIds().contains("a"),
            "comp1 ClusterRecord should list 'a' as a bridge artifact, got: " + comp1.bridgeArtifactIds());
    }

    // -----------------------------------------------------------------------
    // Test 4: generationId propagated to all ClusterRecords
    // -----------------------------------------------------------------------
    @Test
    void generationIdPropagatedToAllRecords() {
        // Simple 3-artifact cluster
        Map<String, String> rawAssignments = Map.of(
            "a", "comp1", "b", "comp1", "c", "comp1"
        );

        Map<String, String> kindIndex = Map.of(
            "a", "java.class", "b", "java.class", "c", "java.class"
        );

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        adj.put("a", new LinkedHashMap<>(Map.of("b", 0.5, "c", 0.5)));
        adj.put("b", new LinkedHashMap<>(Map.of("a", 0.5, "c", 0.5)));
        adj.put("c", new LinkedHashMap<>(Map.of("a", 0.5, "b", 0.5)));

        ClusteringGraph graph = buildGraph(adj);
        ClusterPostProcessor.Result result = processor.process(
            rawAssignments, graph, DEFAULT_CONFIG, kindIndex, null, "gen-test-42"
        );

        assertFalse(result.clusters().isEmpty(), "Should have at least one cluster");
        for (ClusterRecord cr : result.clusters()) {
            assertEquals("gen-test-42", cr.generationId(),
                "generationId should be 'gen-test-42' on all ClusterRecords");
        }
    }
}
