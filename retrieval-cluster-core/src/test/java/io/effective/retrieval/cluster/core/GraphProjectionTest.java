package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphProjectionTest {

    private static final String GEN = "gen-1";
    private static final String PRODUCER = "test-producer";

    private static Evidence ev() {
        return new Evidence(PRODUCER, "source.txt", 1, 1, "", "test evidence", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String kind, String module) {
        String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        // Shorten qualifiedName for java.class to keep it simple
        String qualifiedName = "com.example." + name.replaceAll("[^a-zA-Z0-9]", "_");
        return new Artifact(id, kind, module, name, qualifiedName, "summary", "",
                "Foo.java:1", Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static Link link(String id, String src, String tgt, String kind, Confidence conf) {
        return new Link(id, src, tgt, kind, conf, "reason", Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static GraphSnapshot buildSnapshot(List<Artifact> artifacts, List<Link> links) {
        GraphSnapshotStore store = new GraphSnapshotStore();
        return store.build(GEN, GEN, artifacts, links);
    }

    // Test 1: Registered kind produces correct edge weight
    @Test
    void registeredKindProducesCorrectEdgeWeight() {
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("java.class:B", "java.class", "root");
        Link l = link("l-1", "java.class:A", "java.class:B", "calls", Confidence.INFERRED);

        GraphSnapshot snapshot = buildSnapshot(List.of(a, b), List.of(l));

        ClusteringLinkScope registry = new ClusteringLinkScope(
            Map.of("calls", LinkTypeTier.STRUCTURAL_MEDIUM),
            Map.of("java.class", "java-source"));

        ClusteringConfig config = ClusteringConfig.defaults();
        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, config);

        // Expected: STRUCTURAL_MEDIUM (0.65) × INFERRED (0.85) = 0.5525
        double expected = 0.65 * 0.85;
        assertTrue(graph.adjacency.containsKey("java.class:A"),
                "adjacency should contain java.class:A");
        assertTrue(graph.adjacency.get("java.class:A").containsKey("java.class:B"),
                "adjacency[A] should contain B");
        assertEquals(expected, graph.adjacency.get("java.class:A").get("java.class:B"), 0.001,
                "Edge weight should be tier × confidence");
    }

    // Test 2: Unregistered kind produces NO edge
    @Test
    void unregisteredKindProducesNoEdge() {
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("java.class:B", "java.class", "root");
        Link l = link("l-1", "java.class:A", "java.class:B", "unknown.link", Confidence.INFERRED);

        GraphSnapshot snapshot = buildSnapshot(List.of(a, b), List.of(l));

        ClusteringLinkScope registry = new ClusteringLinkScope(
            Map.of("calls", LinkTypeTier.STRUCTURAL_MEDIUM),
            Map.of("java.class", "java-source"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        assertTrue(graph.adjacency.isEmpty() ||
                !graph.adjacency.containsKey("java.class:A") ||
                graph.adjacency.get("java.class:A").isEmpty(),
                "Unregistered link kind should produce no edge");
    }

    // Test 3: Cross-stack bonus applied (capped at tier value)
    @Test
    void crossStackBonusApplied() {
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("spring.bean:B", "spring.bean", "root");
        Link l = link("l-1", "java.class:A", "spring.bean:B", "injects", Confidence.EXACT);

        GraphSnapshot snapshot = buildSnapshot(List.of(a, b), List.of(l));

        ClusteringLinkScope registry = new ClusteringLinkScope(
            Map.of("injects", LinkTypeTier.STRUCTURAL_STRONG),
            Map.of("java.class", "java-source", "spring.bean", "spring-beans"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        // tier=1.00 × conf=1.0 + bonus=0.15 capped at tier=1.00 → 1.00
        assertTrue(graph.adjacency.containsKey("java.class:A"), "adjacency should contain A");
        assertEquals(1.00, graph.adjacency.get("java.class:A").get("spring.bean:B"), 0.001,
                "Cross-stack edge weight should be capped at tier.weight()=1.00");
    }

    // Test 4: Bidirectional links merge to max weight
    @Test
    void bidirectionalLinksMergeToMaxWeight() {
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("java.class:B", "java.class", "root");
        // A→B with EXACT (weight 0.65×1.0 = 0.65)
        Link l1 = link("l-1", "java.class:A", "java.class:B", "calls", Confidence.EXACT);
        // B→A with INFERRED (weight 0.65×0.85 = 0.5525)
        Link l2 = link("l-2", "java.class:B", "java.class:A", "calls", Confidence.INFERRED);

        GraphSnapshot snapshot = buildSnapshot(List.of(a, b), List.of(l1, l2));

        ClusteringLinkScope registry = new ClusteringLinkScope(
            Map.of("calls", LinkTypeTier.STRUCTURAL_MEDIUM),
            Map.of("java.class", "java-source"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        double expectedMax = 0.65 * 1.0; // 0.65
        assertTrue(graph.adjacency.containsKey("java.class:A"), "adjacency should contain A");
        assertTrue(graph.adjacency.containsKey("java.class:B"), "adjacency should contain B");
        assertEquals(expectedMax, graph.adjacency.get("java.class:A").get("java.class:B"), 0.001,
                "A→B should have max weight");
        assertEquals(expectedMax, graph.adjacency.get("java.class:B").get("java.class:A"), 0.001,
                "B→A should also have max weight (symmetric)");
    }

    // Test 5: Edge below pruning threshold is dropped
    @Test
    void edgeBelowPruningThresholdIsDropped() {
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("java.class:B", "java.class", "root");
        // WEAK (0.15) × HEURISTIC (0.55) = 0.0825 < 0.10 threshold
        Link l = link("l-1", "java.class:A", "java.class:B", "weak", Confidence.HEURISTIC);

        GraphSnapshot snapshot = buildSnapshot(List.of(a, b), List.of(l));

        ClusteringLinkScope registry = new ClusteringLinkScope(
            Map.of("weak", LinkTypeTier.WEAK),
            Map.of("java.class", "java-source"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        // Edge should be absent due to pruning
        boolean edgePresent = graph.adjacency.containsKey("java.class:A") &&
                graph.adjacency.get("java.class:A").containsKey("java.class:B");
        assertFalse(edgePresent, "Edge below pruning threshold (0.10) should be dropped");
    }

    // Test 6: Hub degree penalty applied
    @Test
    void hubDegreePenaltyApplied() {
        // Create a hub with 20 connections and 20 non-hub nodes with just 1 connection each to hub
        // With hubDegreeThresholdPercentile=0.98 and 21 nodes, threshold index = floor(21*0.98) = 20
        // So threshold = sorted[20] = 20 (hub's own degree at index 20) — hub doesn't exceed itself
        // Let's use: 1 hub + 29 targets so hub has degree 29; others have degree 1
        // total = 30, threshold index = floor(30*0.98) = 29, sorted[29] = 29 (hub's degree)
        // hub degree 29 > threshold 29? No. Let's try 1 hub + 50 targets = 51 total
        // threshold index = floor(51*0.98) = 49, sorted[49] = 50 (hub degree since it's largest)
        // hub degree 50 > 50? No.
        // Actually with floor percentile, hub == threshold edge case.
        // Use 1 hub + 10 non-hub nodes + 2 "reference" nodes (to make hub clearly above percentile)
        // Actually: create hub connected to 10 nodes; non-hub pair connected to each other
        // Total nodes: 1 hub + 10 targets + (enough noise nodes to push hub above percentile)
        // Keep it simple: hub degree = 10; other nodes have degree 1.
        // With 11 nodes total (1 hub + 10 targets), threshold idx = floor(11*0.98) = 10, sorted[10] = 10
        // Hub degree 10 NOT > 10.
        // Need hub degree STRICTLY > threshold: create 11 nodes + hub, hub connects to all 11
        // threshold idx = floor(12*0.98) = 11, sorted[11] = 11 = hub degree. NOT > 11.
        // The spec says: hub if degree > thresholdDegree AND thresholdDegree > 0
        // So the hub must have degree > the percentile value. The only way is if the hub's degree
        // exceeds the value at that percentile index. If there are low-degree nodes below it, it works.
        //
        // Solution: 1 hub (degree 5), 5 leaf nodes (degree 1 each), 5 isolated nodes (degree 0 each)
        // total = 11, sorted degrees = [0,0,0,0,0,1,1,1,1,1,5]
        // threshold idx = floor(11*0.98) = 10, sorted[10] = 5 = hub degree. Hub NOT > 5.
        //
        // Add more isolated: 1 hub (degree 5), 5 leaf nodes, 95 isolated nodes = 101 total
        // sorted = [0×95, 1×5, 5] at indices [0..94, 95..99, 100]
        // threshold idx = floor(101*0.98) = 98, sorted[98] = 1. Hub degree 5 > 1. YES!
        // Hub penalty = originalWeight × (1 / 5) for STRUCTURAL_MEDIUM×EXACT = 0.65 × 0.2 = 0.13

        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();

        Artifact hub = artifact("java.class:Hub", "java.class", "root");
        artifacts.add(hub);

        // 5 leaf nodes connected to hub
        List<String> leafIds = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            String id = "java.class:Leaf" + i;
            leafIds.add(id);
            artifacts.add(artifact(id, "java.class", "root"));
            links.add(link("l-" + i, "java.class:Hub", id, "calls", Confidence.EXACT));
        }

        // 95 isolated nodes (no edges) — just to push threshold below hub's degree
        for (int i = 1; i <= 95; i++) {
            artifacts.add(artifact("java.class:Isolated" + i, "java.class", "root"));
        }

        GraphSnapshot snapshot = buildSnapshot(artifacts, links);

        ClusteringLinkScope registry = new ClusteringLinkScope(
            Map.of("calls", LinkTypeTier.STRUCTURAL_MEDIUM),
            Map.of("java.class", "java-source"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        // Hub should have been identified and edges penalized
        // Without penalty: STRUCTURAL_MEDIUM (0.65) × EXACT (1.0) = 0.65
        // Hub has degree 5, threshold degree = sorted[98] = 1 (among 101 nodes)
        // penalty factor = 1/5 = 0.2, penalized weight = 0.65 × 0.2 = 0.13
        // 0.13 > 0.10 pruning threshold, so edges remain but are reduced
        assertTrue(graph.hubArtifactIds.contains("java.class:Hub"),
                "Hub should be identified in hubArtifactIds");
        // Hub edges should be penalized below non-hub value 0.65
        if (graph.adjacency.containsKey("java.class:Hub") &&
                !graph.adjacency.get("java.class:Hub").isEmpty()) {
            double hubEdgeWeight = graph.adjacency.get("java.class:Hub").values().iterator().next();
            assertTrue(hubEdgeWeight < 0.65,
                    "Hub edge weight should be reduced below non-hub weight of 0.65, was: " + hubEdgeWeight);
        }
    }
}
