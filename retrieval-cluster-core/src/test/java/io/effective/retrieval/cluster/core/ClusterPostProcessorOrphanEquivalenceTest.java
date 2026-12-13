package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 080 — golden-output equivalence for the linearized orphan assignment.
 *
 * <p>The production {@link ClusterPostProcessor} (member→index map) MUST place every
 * orphan into the exact same cluster (or promote it standalone) as
 * {@link LegacyClusterPostProcessorReference} (per-orphan/per-normal scan). Covers
 * FR-005/FR-006 and SC-001, plus the Risk C (standalone-promoted cascade) and Risk D
 * (min-index, not weight) cases from the design critique.
 */
class ClusterPostProcessorOrphanEquivalenceTest {

    private final ClusterPostProcessor production = new ClusterPostProcessor();
    private final LegacyClusterPostProcessorReference reference = new LegacyClusterPostProcessorReference();
    // Feature 081: this suite proves the LEGACY promote-standalone orphan behavior (the
    // pre-081 algorithm captured by LegacyClusterPostProcessorReference). Since 081 makes
    // dropping the default, pin dropUnclusteredOrphans=false so the equivalence remains
    // valid — this doubles as the 081 back-compat proof that the false path == pre-081.
    private static final ClusteringConfig CONFIG =
            ClusteringConfig.defaults().withDropUnclusteredOrphans(false); // minClusterSize=3

    private ClusteringGraph graph(Map<String, Map<String, Double>> adjacency, Set<String> all) {
        return new ClusteringGraph(adjacency, Set.of(), all);
    }

    private static void put(Map<String, Map<String, Double>> adj, String a, String b, double w) {
        adj.computeIfAbsent(a, k -> new LinkedHashMap<>()).put(b, w);
        adj.computeIfAbsent(b, k -> new LinkedHashMap<>()).put(a, w);
    }

    private static void assertOrphanPlacementEquivalent(
            ClusterPostProcessor.Result prod, LegacyClusterPostProcessorReference.Result ref) {
        // Same membership keys and, per key, same primary/secondary/weight.
        assertThat(prod.memberships().keySet()).isEqualTo(ref.memberships().keySet());
        for (String id : ref.memberships().keySet()) {
            ClusterMembership p = prod.memberships().get(id);
            ClusterMembership r = ref.memberships().get(id);
            assertThat(p.primaryClusterId()).as("primary for %s", id).isEqualTo(r.primaryClusterId());
            assertThat(p.secondaryClusterIds()).as("secondary for %s", id).isEqualTo(r.secondaryClusterIds());
            assertThat(p.membershipWeight()).as("weight for %s", id).isEqualTo(r.membershipWeight());
        }
        // Same cluster set (ids + member order).
        assertThat(prod.clusters()).containsExactlyElementsOf(ref.clusters());
    }

    // ---------------------------------------------------------------------
    // T010 — broad equivalence over a mixed orphan fixture
    // ---------------------------------------------------------------------
    @Test
    void mixedOrphanFixtureMatchesLegacy() {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        // normal X (index 0): a,b,c ; normal Y (index 1): d,e,f
        component(raw, kinds, "x", "a", "b", "c");
        component(raw, kinds, "y", "d", "e", "f");
        // orphan O1 (o1,o2): strong edge into Y only
        component(raw, kinds, "o1c", "o1", "o2");
        // orphan O2 (p1,p2): no strong edge → standalone
        component(raw, kinds, "o2c", "p1", "p2");

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6); put(adj, "b", "c", 0.6);
        put(adj, "d", "e", 0.6); put(adj, "e", "f", 0.6);
        put(adj, "o1", "d", 0.7);      // O1 → Y
        put(adj, "o1", "o2", 0.4);
        put(adj, "p1", "p2", 0.3);     // O2 isolated

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        assertOrphanPlacementEquivalent(
                production.process(raw, g, CONFIG, kinds, null, "gen"),
                reference.process(raw, g, CONFIG, kinds, null, "gen"));
    }

    // ---------------------------------------------------------------------
    // T011 — selection is by LOWEST qualifying index, never edge weight (Risk D)
    // ---------------------------------------------------------------------
    @Test
    void orphanMergesIntoLowestIndexNotStrongestEdge() {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        component(raw, kinds, "x", "a", "b", "c"); // index 0
        component(raw, kinds, "y", "d", "e", "f"); // index 1
        component(raw, kinds, "oc", "o1", "o2");   // orphan

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6); put(adj, "b", "c", 0.6);
        put(adj, "d", "e", 0.6); put(adj, "e", "f", 0.6);
        put(adj, "o1", "d", 0.99); // strong edge to index 1
        put(adj, "o1", "a", 0.51); // just-qualifying edge to index 0

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, null, "gen");
        LegacyClusterPostProcessorReference.Result ref = reference.process(raw, g, CONFIG, kinds, null, "gen");

        assertOrphanPlacementEquivalent(prod, ref);
        // Orphan landed in X (the cluster containing 'a' — index 0), not Y (containing 'd').
        String xCluster = prod.memberships().get("a").primaryClusterId();
        String yCluster = prod.memberships().get("d").primaryClusterId();
        assertThat(prod.memberships().get("o1").primaryClusterId()).isEqualTo(xCluster);
        assertThat(prod.memberships().get("o1").primaryClusterId()).isNotEqualTo(yCluster);
    }

    // ---------------------------------------------------------------------
    // T012 — cascade via an already-MERGED orphan
    // ---------------------------------------------------------------------
    @Test
    void orphanCascadesViaAlreadyMergedOrphan() {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        component(raw, kinds, "x", "a", "b", "c"); // index 0
        component(raw, kinds, "oA", "o1", "o2");   // orphan A → merges into X
        component(raw, kinds, "oB", "p1", "p2");   // orphan B → attaches via A's member o1

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6); put(adj, "b", "c", 0.6);
        put(adj, "o1", "a", 0.6);  // A → X
        put(adj, "p1", "o1", 0.6); // B → A's member (no direct edge to a/b/c)

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, null, "gen");
        LegacyClusterPostProcessorReference.Result ref = reference.process(raw, g, CONFIG, kinds, null, "gen");

        assertOrphanPlacementEquivalent(prod, ref);
        String xCluster = prod.memberships().get("a").primaryClusterId();
        assertThat(prod.memberships().get("p1").primaryClusterId()).isEqualTo(xCluster);
    }

    // ---------------------------------------------------------------------
    // T013 — cascade via an already-PROMOTED-STANDALONE orphan (Risk C)
    // ---------------------------------------------------------------------
    @Test
    void orphanCascadesViaStandalonePromotedOrphan() {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        component(raw, kinds, "x", "a", "b", "c"); // index 0 (A does NOT connect here)
        component(raw, kinds, "oA", "o1", "o2");   // orphan A → promoted standalone (index 1)
        component(raw, kinds, "oB", "p1", "p2");   // orphan B → must attach to A's promoted cluster

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6); put(adj, "b", "c", 0.6);
        put(adj, "o1", "o2", 0.4); // A internally weak, no edge to X → standalone
        put(adj, "p1", "o1", 0.6); // B → A's member only

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, null, "gen");
        LegacyClusterPostProcessorReference.Result ref = reference.process(raw, g, CONFIG, kinds, null, "gen");

        assertOrphanPlacementEquivalent(prod, ref);
        // B merges into A's promoted cluster — NOT promoted separately, NOT into X.
        String aCluster = prod.memberships().get("o1").primaryClusterId();
        String xCluster = prod.memberships().get("a").primaryClusterId();
        assertThat(prod.memberships().get("p1").primaryClusterId()).isEqualTo(aCluster);
        assertThat(prod.memberships().get("p1").primaryClusterId()).isNotEqualTo(xCluster);
        // A+B fused into one 4-member cluster (o1,o2,p1,p2).
        assertThat(prod.clusters())
                .filteredOn(c -> c.memberArtifactIds().contains("o1"))
                .singleElement()
                .satisfies(c -> assertThat(c.memberArtifactIds())
                        .containsExactlyInAnyOrder("o1", "o2", "p1", "p2"));
    }

    // ---------------------------------------------------------------------
    // T014 — orphan with no qualifying edge is promoted standalone
    // ---------------------------------------------------------------------
    @Test
    void orphanWithNoStrongEdgePromotedStandalone() {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        component(raw, kinds, "x", "a", "b", "c");
        component(raw, kinds, "oc", "o1", "o2");

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6); put(adj, "b", "c", 0.6);
        put(adj, "o1", "a", 0.4);  // below 0.50 → does not qualify
        put(adj, "o1", "o2", 0.3);

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, null, "gen");
        LegacyClusterPostProcessorReference.Result ref = reference.process(raw, g, CONFIG, kinds, null, "gen");

        assertOrphanPlacementEquivalent(prod, ref);
        // Orphan is its own 2-member isolated cluster.
        assertThat(prod.clusters())
                .filteredOn(c -> c.memberArtifactIds().contains("o1"))
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.memberArtifactIds()).containsExactly("o1", "o2");
                    assertThat(c.riskTags()).contains("isolated");
                });
        assertThat(prod.memberships().get("o1").primaryClusterId())
                .isNotEqualTo(prod.memberships().get("a").primaryClusterId());
    }

    // ---------------------------------------------------------------------
    // helper: a component whose members are all java.class
    // ---------------------------------------------------------------------
    private static void component(Map<String, String> raw, Map<String, String> kinds,
                                 String componentId, String... members) {
        for (String m : members) {
            raw.put(m, componentId);
            kinds.put(m, "java.class");
        }
    }
}
