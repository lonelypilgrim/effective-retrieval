package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GraphProjectionEdgeCasesTest {

    private static final String GEN = "gen-edge";
    private static final String PRODUCER = "edge-producer";

    private static Evidence ev() {
        return new Evidence(PRODUCER, "src.txt", 1, 1, "", "evidence", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String kind, String module) {
        String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        String qname = "com.example." + name.replaceAll("[^a-zA-Z0-9]", "_");
        return new Artifact(id, kind, module, name, qname, "summary", "",
                "Src.java:1", Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static Link link(String id, String src, String tgt, String kind, Confidence conf) {
        return new Link(id, src, tgt, kind, conf, "reason", Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static GraphSnapshot buildSnapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    // -----------------------------------------------------------------------
    // Test 1: Empty snapshot produces empty graph
    // -----------------------------------------------------------------------
    @Test
    void emptySnapshotProducesEmptyGraph() {
        GraphSnapshot snapshot = buildSnapshot(List.of(), List.of());

        ClusteringLinkScope registry = new ClusteringLinkScope(
                Map.of("calls", LinkTypeTier.STRUCTURAL_MEDIUM),
                Map.of("java.class", "java-source"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        assertTrue(graph.allArtifactIds.isEmpty(),
                "Empty snapshot should produce empty allArtifactIds");
        assertTrue(graph.adjacency.isEmpty(),
                "Empty snapshot should produce empty adjacency");
    }

    // -----------------------------------------------------------------------
    // Test 2: All edges below pruning threshold → no edges in output graph
    // -----------------------------------------------------------------------
    @Test
    void allEdgesBelowPruningThresholdProducesNoConnections() {
        // WEAK (0.15) × HEURISTIC (0.55) = 0.0825 < edgePruningThreshold (0.10)
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("java.class:B", "java.class", "root");
        Artifact c = artifact("java.class:C", "java.class", "root");
        Link l1 = link("l-1", "java.class:A", "java.class:B", "weak.link", Confidence.HEURISTIC);
        Link l2 = link("l-2", "java.class:B", "java.class:C", "weak.link", Confidence.HEURISTIC);

        GraphSnapshot snapshot = buildSnapshot(List.of(a, b, c), List.of(l1, l2));

        ClusteringLinkScope registry = new ClusteringLinkScope(
                Map.of("weak.link", LinkTypeTier.WEAK),
                Map.of("java.class", "java-source"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        // allArtifactIds includes all owned-kind artifacts, but adjacency has no edges
        assertTrue(graph.allArtifactIds.contains("java.class:A"),
                "allArtifactIds should still contain java.class:A (owned kind)");
        assertTrue(graph.allArtifactIds.contains("java.class:B"),
                "allArtifactIds should still contain java.class:B");
        assertTrue(graph.allArtifactIds.contains("java.class:C"),
                "allArtifactIds should still contain java.class:C");

        // No adjacency entries should exist (all edges pruned)
        boolean anyEdge = graph.adjacency.values().stream().anyMatch(m -> !m.isEmpty());
        assertFalse(anyEdge,
                "All edges below pruning threshold (0.0825 < 0.10) should be dropped");
    }

    // -----------------------------------------------------------------------
    // Test 3: Cross-stack bonus is capped at tier.weight()
    // -----------------------------------------------------------------------
    @Test
    void crossStackBonusCappedAtTierValue() {
        // java.class:A (plugin "java-source") → spring.bean:B (plugin "spring-beans")
        // Link tier = STRUCTURAL_MEDIUM (0.65), Confidence = EXACT (1.0)
        // raw weight = 0.65 × 1.0 = 0.65
        // cross-stack bonus = 0.15 → 0.65 + 0.15 = 0.80, but capped at tier.weight()=0.65
        // Final: Math.min(0.80, 0.65) = 0.65
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("spring.bean:B", "spring.bean", "root");
        Link l = link("l-1", "java.class:A", "spring.bean:B", "injects", Confidence.EXACT);

        GraphSnapshot snapshot = buildSnapshot(List.of(a, b), List.of(l));

        ClusteringLinkScope registry = new ClusteringLinkScope(
                Map.of("injects", LinkTypeTier.STRUCTURAL_MEDIUM),
                Map.of("java.class", "java-source", "spring.bean", "spring-beans"));

        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, ClusteringConfig.defaults());

        assertTrue(graph.adjacency.containsKey("java.class:A"),
                "adjacency should contain java.class:A");
        assertTrue(graph.adjacency.get("java.class:A").containsKey("spring.bean:B"),
                "adjacency[A] should contain spring.bean:B");

        double weight = graph.adjacency.get("java.class:A").get("spring.bean:B");
        assertEquals(0.65, weight, 0.001,
                "Cross-stack bonus on STRUCTURAL_MEDIUM (0.65) with EXACT should be capped at 0.65, not 0.80");
    }

    // -----------------------------------------------------------------------
    // Test 4: No contributions registered → empty graph (no owned artifact kinds)
    // -----------------------------------------------------------------------
    @Test
    void noContributionsRegisteredProducesEmptyGraph() {
        Artifact a = artifact("java.class:A", "java.class", "root");
        Artifact b = artifact("java.class:B", "java.class", "root");
        Artifact c = artifact("java.class:C", "java.class", "root");
        Link l1 = link("l-1", "java.class:A", "java.class:B", "calls", Confidence.EXACT);
        Link l2 = link("l-2", "java.class:B", "java.class:C", "calls", Confidence.EXACT);
        Link l3 = link("l-3", "java.class:A", "java.class:C", "calls", Confidence.EXACT);
        Artifact d = artifact("java.class:D", "java.class", "root");
        Artifact e = artifact("java.class:E", "java.class", "root");
        Link l4 = link("l-4", "java.class:D", "java.class:E", "calls", Confidence.EXACT);

        GraphSnapshot snapshot = buildSnapshot(
                List.of(a, b, c, d, e),
                List.of(l1, l2, l3, l4));

        // Empty scope: no link kinds, no owned artifact kinds
        ClusteringLinkScope emptyRegistry = new ClusteringLinkScope(Map.of(), Map.of());

        ClusteringGraph graph = new GraphProjection().project(snapshot, emptyRegistry, ClusteringConfig.defaults());

        // No owned kinds → no artifacts tracked → empty allArtifactIds
        assertTrue(graph.allArtifactIds.isEmpty(),
                "Scope with no contributions should produce empty allArtifactIds");
        assertTrue(graph.adjacency.isEmpty(),
                "Scope with no contributions should produce empty adjacency");
    }
}
