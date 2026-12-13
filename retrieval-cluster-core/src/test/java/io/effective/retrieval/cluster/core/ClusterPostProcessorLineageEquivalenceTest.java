package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 080 — golden-output equivalence for the linearized lineage computation.
 *
 * <p>The production {@link ClusterPostProcessor} (entrypoint inverted index) produced a
 * {@code List<ClusterLineageEntry>} identical to {@link LegacyClusterPostProcessorReference}
 * (all-pairs). Feature 444 (GPH-01) retired that equivalence where the legacy output encoded
 * the defect: a prior with two successors labelled MERGE, a one-to-one weak overlap labelled
 * SPLIT, and a current overlapping two priors keeping only the best one. Those two cases now
 * assert the overlap-graph semantics exactly. The order fixture and the entrypoint invariant
 * guard are unchanged by 444 and still compare against the legacy reference.
 */
class ClusterPostProcessorLineageEquivalenceTest {

    private final ClusterPostProcessor production = new ClusterPostProcessor();
    private final LegacyClusterPostProcessorReference reference = new LegacyClusterPostProcessorReference();
    private static final ClusteringConfig CONFIG = ClusteringConfig.defaults();

    private ClusteringGraph graph(Map<String, Map<String, Double>> adjacency, Set<String> all) {
        return new ClusteringGraph(adjacency, Set.of(), all);
    }

    /** Hand-built prior cluster: only id + entrypoints are read by lineage. */
    private static ClusterRecord prior(String id, List<String> entrypoints) {
        return new ClusterRecord(id, id, id, entrypoints, List.of(), entrypoints,
                Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                "hash-" + id, "gen-prior", List.of());
    }

    private static ClusterSnapshot snapshot(List<ClusterRecord> clusters) {
        return new ClusterSnapshot("cluster-snapshot.v1", "gen-prior",
                clusters.size(), 0, clusters, Map.of());
    }

    // ---------------------------------------------------------------------
    // T003 — STABLE / DRIFT / SPLIT / NEW in one fixture, exact semantic list (444)
    // ---------------------------------------------------------------------
    @Test
    void lineageEventsFollowTheOverlapGraphAcrossStableDriftSplitNew() {
        // Current clusters are produced by process(); entrypoints are the struts.action
        // members of each component (in member order). Filler java.class members only
        // pad to minClusterSize and never become entrypoints.
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();

        // C1: entrypoints {s1,s2,s3,s4} → exact match of prior P1 → STABLE (Jaccard 1.0)
        addComponent(raw, kinds, "c1", List.of("s1", "s2", "s3", "s4"), List.of("c1f1", "c1f2"));
        // C2: entrypoints {t1,t2,x1,x2} → shares t1,t2 with P2 → 2/6 ≈ 0.33 → DRIFT (444; legacy said SPLIT)
        addComponent(raw, kinds, "c2", List.of("t1", "t2", "x1", "x2"), List.of("c2f1", "c2f2"));
        // C3: entrypoints {z1,z2,z3} → shares nothing → NEW
        addComponent(raw, kinds, "c3", List.of("z1", "z2", "z3"), List.of("c3f1", "c3f2"));
        // C4a {m1,p1} and C4b {m2,p2} → both overlap P4 {m1,m2} → SPLIT (444; legacy said MERGE)
        addComponent(raw, kinds, "c4a", List.of("m1", "p1"), List.of("c4af1", "c4af2"));
        addComponent(raw, kinds, "c4b", List.of("m2", "p2"), List.of("c4bf1", "c4bf2"));

        ClusterSnapshot previous = snapshot(List.of(
                prior("P1", List.of("s1", "s2", "s3", "s4")),
                prior("P2", List.of("t1", "t2", "t3", "t4")),
                prior("P3", List.of("u1", "u2", "u3", "u4")),
                prior("P4", List.of("m1", "m2"))
        ));

        ClusteringGraph g = graph(disconnected(raw.keySet()), Set.copyOf(raw.keySet()));

        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, previous, "gen-cur");

        // Feature 444: exact, order-sensitive semantics (the legacy reference encoded the defect here).
        assertThat(prod.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P1", List.of(idOwning(prod, "s1")), "STABLE", 1.0),
                new ClusterLineageEntry("P2", List.of(idOwning(prod, "t1")), "DRIFT", 2.0 / 6.0),
                new ClusterLineageEntry("P4", List.of(idOwning(prod, "m1"), idOwning(prod, "m2")), "SPLIT", 1.0 / 3.0),
                new ClusterLineageEntry(null, List.of(idOwning(prod, "z1")), "NEW", 0.0));
    }

    // ---------------------------------------------------------------------
    // T004 — two priors with equal overlap of one current. Legacy kept the earliest
    //        prior only; feature 444 reports a MERGE from each, in prior order.
    // ---------------------------------------------------------------------
    @Test
    void equalOverlapWithTwoPriorsIsAMergeFromEachInPriorOrder() {
        // Current cluster C entrypoints in member order [eHigh, eLow]:
        //   eHigh maps to P_high (snapshot index 1), eLow maps to P_low (index 0).
        // Both priors yield Jaccard 0.5 vs C{eHigh,eLow}. Both are predecessors, reported in
        // prior-index order even though eHigh is discovered first.
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        addComponent(raw, kinds, "c", List.of("eHigh", "eLow"), List.of("cf1", "cf2"));

        ClusterSnapshot previous = snapshot(List.of(
                prior("P_low", List.of("eLow")),   // index 0
                prior("P_high", List.of("eHigh"))  // index 1
        ));

        ClusteringGraph g = graph(disconnected(raw.keySet()), Set.copyOf(raw.keySet()));

        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, previous, "gen-cur");

        String c = idOwning(prod, "eHigh");
        assertThat(prod.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P_low", List.of(c), "MERGE", 0.5),
                new ClusterLineageEntry("P_high", List.of(c), "MERGE", 0.5));
    }

    // ---------------------------------------------------------------------
    // T005 — list ordering: prior-match entries first (in prior-match order),
    //        then NEW entries in current-cluster order (Risk E)
    // ---------------------------------------------------------------------
    @Test
    void lineageListOrderMatchesLegacyExactly() {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        addComponent(raw, kinds, "a", List.of("s1", "s2", "s3"), List.of("af1", "af2")); // STABLE vs P1
        addComponent(raw, kinds, "b", List.of("w1", "w2", "w3"), List.of("bf1", "bf2")); // NEW
        addComponent(raw, kinds, "c", List.of("t1", "t2", "t3"), List.of("cf1", "cf2")); // STABLE vs P2

        ClusterSnapshot previous = snapshot(List.of(
                prior("P1", List.of("s1", "s2", "s3")),
                prior("P2", List.of("t1", "t2", "t3"))
        ));

        ClusteringGraph g = graph(disconnected(raw.keySet()), Set.copyOf(raw.keySet()));

        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, previous, "gen-cur");
        LegacyClusterPostProcessorReference.Result ref = reference.process(raw, g, CONFIG, kinds, previous, "gen-cur");

        // Same entries AND same order.
        assertThat(prod.lineageEntries()).containsExactlyElementsOf(ref.lineageEntries());
        // The NEW entry trails the prior-matched ones (legacy emits NEW in Step 4).
        assertThat(prod.lineageEntries().get(prod.lineageEntries().size() - 1).event()).isEqualTo("NEW");
    }

    // ---------------------------------------------------------------------
    // T006 — invariant guard: every current cluster has ≥1 entrypoint, so the
    //        both-empty Jaccard 1.0 branch stays unreachable (Risk A)
    // ---------------------------------------------------------------------
    @Test
    void everyCurrentClusterHasAtLeastOneEntrypoint() {
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        // A component with NO entrypoint-kind member → entrypoint falls back to first member.
        addComponent(raw, kinds, "plain", List.of(), List.of("g1", "g2", "g3"));
        addComponent(raw, kinds, "withaction", List.of("s1"), List.of("h1", "h2"));

        ClusteringGraph g = graph(disconnected(raw.keySet()), Set.copyOf(raw.keySet()));
        ClusterPostProcessor.Result prod = production.process(raw, g, CONFIG, kinds, null, "gen-cur");

        assertThat(prod.clusters()).isNotEmpty();
        assertThat(prod.clusters())
                .allSatisfy(c -> assertThat(c.entrypointArtifactIds()).isNotEmpty());
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    /**
     * Adds a component to {@code raw}/{@code kinds}: {@code actionMembers} are
     * struts.action (become entrypoints, in this order), {@code fillerMembers} are
     * java.class padding. Members are inserted in a stable order so entrypoint order
     * is deterministic.
     */
    private static void addComponent(Map<String, String> raw, Map<String, String> kinds,
                                     String componentId, List<String> actionMembers,
                                     List<String> fillerMembers) {
        for (String m : actionMembers) {
            raw.put(m, componentId);
            kinds.put(m, "struts.action");
        }
        for (String m : fillerMembers) {
            raw.put(m, componentId);
            kinds.put(m, "java.class");
        }
    }

    /** Id of the current cluster whose entrypoints include {@code entrypoint}. */
    private static String idOwning(ClusterPostProcessor.Result result, String entrypoint) {
        return result.clusters().stream().filter(c -> c.entrypointArtifactIds().contains(entrypoint))
                .findFirst().orElseThrow().id();
    }

    /** Adjacency with every node present but no edges (lineage ignores edges). */
    private static Map<String, Map<String, Double>> disconnected(Set<String> ids) {
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        for (String id : ids) {
            adj.put(id, Map.of());
        }
        return adj;
    }
}
