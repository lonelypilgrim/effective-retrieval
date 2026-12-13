package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.Diagnostic;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 081 (US1) — dropping unmergeable sub-minClusterSize orphans by default, configurable.
 * minClusterSize=3 (defaults); dropUnclusteredOrphans defaults to true.
 */
class ClusterPostProcessorDropOrphansTest {

    private final ClusterPostProcessor processor = new ClusterPostProcessor();
    private static final ClusteringConfig DROP = ClusteringConfig.defaults(); // dropUnclusteredOrphans=true
    private static final ClusteringConfig KEEP = ClusteringConfig.defaults().withDropUnclusteredOrphans(false);

    private ClusteringGraph graph(Map<String, Map<String, Double>> adj, Set<String> all) {
        return new ClusteringGraph(adj, Set.of(), all);
    }

    private static void put(Map<String, Map<String, Double>> adj, String a, String b, double w) {
        adj.computeIfAbsent(a, k -> new LinkedHashMap<>()).put(b, w);
        adj.computeIfAbsent(b, k -> new LinkedHashMap<>()).put(a, w);
    }

    private static void comp(Map<String, String> raw, String id, String... members) {
        for (String m : members) {
            raw.put(m, id);
        }
    }

    private static Map<String, String> kinds(Map<String, String> raw) {
        Map<String, String> k = new LinkedHashMap<>();
        raw.keySet().forEach(id -> k.put(id, "java.class"));
        return k;
    }

    // T005 — unmergeable sub-min orphan dropped by default
    @Test
    void dropsUnmergeableSubMinOrphanByDefault() {
        Map<String, String> raw = new LinkedHashMap<>();
        comp(raw, "comp1", "a", "b", "c");   // normal (size 3)
        comp(raw, "compZ", "z");              // orphan (size 1), no strong edge

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6);
        put(adj, "b", "c", 0.6);
        put(adj, "z", "a", 0.4); // below 0.50 — does not qualify for merge

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        ClusterPostProcessor.Result result = processor.process(raw, g, DROP, kinds(raw), null, "gen");

        assertThat(result.clusters()).hasSize(1);
        assertThat(result.memberships().keySet()).containsExactlyInAnyOrder("a", "b", "c");
        assertThat(result.memberships()).doesNotContainKey("z");
    }

    // T006 — a mergeable orphan still merges (drop affects only unmergeable orphans)
    @Test
    void keepsMergedOrphanUnchanged() {
        Map<String, String> raw = new LinkedHashMap<>();
        comp(raw, "comp1", "a", "b", "c");
        comp(raw, "compZ", "z");

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6);
        put(adj, "b", "c", 0.6);
        put(adj, "z", "a", 0.6); // >= 0.50 → z merges into comp1

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        ClusterPostProcessor.Result result = processor.process(raw, g, DROP, kinds(raw), null, "gen");

        assertThat(result.clusters()).hasSize(1);
        assertThat(result.memberships()).containsKey("z");
        assertThat(result.memberships().get("z").primaryClusterId())
                .isEqualTo(result.memberships().get("a").primaryClusterId());
    }

    // T007 — cascade: orphan B attached only to dropped orphan A is also dropped (FR-004a)
    @Test
    void cascadeDropsOrphanAttachedOnlyToDroppedOrphan() {
        Map<String, String> raw = new LinkedHashMap<>();
        comp(raw, "comp1", "a", "b", "c"); // normal
        comp(raw, "compA", "m");           // orphan A (no edge to normal) — processed first
        comp(raw, "compB", "n");           // orphan B (edge only to A's member m)

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6);
        put(adj, "b", "c", 0.6);
        put(adj, "n", "m", 0.6); // B → A's member only; neither reaches the normal cluster

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));

        // Drop: both A and B are dropped (B finds no target because A was never promoted).
        ClusterPostProcessor.Result dropped = processor.process(raw, g, DROP, kinds(raw), null, "gen");
        assertThat(dropped.memberships().keySet()).containsExactlyInAnyOrder("a", "b", "c");
        assertThat(dropped.memberships()).doesNotContainKeys("m", "n");

        // Keep: A promoted standalone, B cascades into A → {m,n} cluster (legacy behavior).
        ClusterPostProcessor.Result kept = processor.process(raw, g, KEEP, kinds(raw), null, "gen");
        assertThat(kept.memberships()).containsKeys("m", "n");
        assertThat(kept.memberships().get("n").primaryClusterId())
                .isEqualTo(kept.memberships().get("m").primaryClusterId());
    }

    // T008 — dropping unrelated orphans never alters a retained cluster's bridges
    // (a ≥0.50 edge from a normal member to an orphan would MERGE it, so a dropped
    // orphan can never be a bridge target — bridges are identical under drop true/false).
    @Test
    void retainedClusterBridgesUnaffectedByDrop() {
        Map<String, String> raw = new LinkedHashMap<>();
        comp(raw, "comp1", "a", "b", "c");
        comp(raw, "comp2", "d", "e", "f");
        comp(raw, "compZ", "z"); // dropped singleton, no strong edge anywhere

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6);
        put(adj, "b", "c", 0.6);
        put(adj, "d", "e", 0.6);
        put(adj, "e", "f", 0.6);
        put(adj, "a", "d", 0.6); // cross-cluster bridge edge between comp1 and comp2
        put(adj, "z", "b", 0.4); // weak — z stays unmergeable

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));

        ClusterPostProcessor.Result dropped = processor.process(raw, g, DROP, kinds(raw), null, "gen");
        ClusterPostProcessor.Result kept = processor.process(raw, g, KEEP, kinds(raw), null, "gen");

        // 'a' bridges to comp2, 'd' bridges to comp1 — present and identical under both modes.
        assertThat(bridgeOf(dropped, "a")).isTrue();
        assertThat(bridgeOf(dropped, "d")).isTrue();
        assertThat(bridgeIdsForClusterContaining(dropped, "a"))
                .isEqualTo(bridgeIdsForClusterContaining(kept, "a"));
        assertThat(bridgeIdsForClusterContaining(dropped, "d"))
                .isEqualTo(bridgeIdsForClusterContaining(kept, "d"));
        // z dropped under DROP, present under KEEP.
        assertThat(dropped.memberships()).doesNotContainKey("z");
        assertThat(kept.memberships()).containsKey("z");
    }

    // T009 — clustering.orphans_dropped emitted once with the exact counts
    @Test
    void emitsOrphansDroppedDiagnosticWithExactCount() {
        Map<String, String> raw = new LinkedHashMap<>();
        comp(raw, "comp1", "a", "b", "c");
        comp(raw, "z1c", "z1");
        comp(raw, "z2c", "z2");
        comp(raw, "z3c", "z3");

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6);
        put(adj, "b", "c", 0.6);
        // z1/z2/z3 fully isolated

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        List<Diagnostic> diags = new ArrayList<>();
        ClusterPostProcessor.Result result = processor.process(raw, g, DROP, kinds(raw), null, "gen", diags::add);

        assertThat(result.memberships().keySet()).containsExactlyInAnyOrder("a", "b", "c");
        List<Diagnostic> dropped = diags.stream()
                .filter(d -> "clustering.orphans_dropped".equals(d.code())).toList();
        assertThat(dropped).hasSize(1);
        assertThat(dropped.get(0).details())
                .containsEntry("droppedArtifactCount", 3)
                .containsEntry("droppedComponentCount", 3);
    }

    // FR-005(b) — an orphan is NOT merged into a normal cluster when the merge would push it
    // past maxClusterSize; the blocked merge falls through to the drop/promote policy. This is
    // what stops the orphan-merge step from re-growing a hairball out of just-split chunks.
    @Test
    void mergeCapBlocksOrphanThatWouldExceedMaxClusterSize() {
        // maxClusterSize=3, minClusterSize=2: {a,b,c} is a normal cluster AT the cap; z is a
        // size-1 orphan with a strong edge to 'a' that would (legacy) merge → size 4 > 3.
        ClusteringConfig capDrop = new ClusteringConfig(true, 0.98, 0.10, 0.15, 3, 2, 0.30, 0.65);
        ClusteringConfig capKeep = capDrop.withDropUnclusteredOrphans(false);

        Map<String, String> raw = new LinkedHashMap<>();
        comp(raw, "comp1", "a", "b", "c"); // size 3 == maxClusterSize
        comp(raw, "compZ", "z");           // size 1 orphan

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6);
        put(adj, "b", "c", 0.6);
        put(adj, "z", "a", 0.6); // strong edge — would merge if not for the cap

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));

        // Drop: merge blocked → z dropped; {a,b,c} stays at the cap.
        ClusterPostProcessor.Result dropped = processor.process(raw, g, capDrop, kinds(raw), null, "gen");
        assertThat(dropped.memberships()).doesNotContainKey("z");
        assertThat(dropped.clusters()).allSatisfy(c -> assertThat(c.memberArtifactIds().size()).isLessThanOrEqualTo(3));

        // Keep: merge blocked → z promoted standalone (its own cluster), NOT inside {a,b,c}.
        ClusterPostProcessor.Result kept = processor.process(raw, g, capKeep, kinds(raw), null, "gen");
        assertThat(kept.memberships()).containsKey("z");
        assertThat(kept.memberships().get("z").primaryClusterId())
                .isNotEqualTo(kept.memberships().get("a").primaryClusterId());
        assertThat(kept.clusters()).allSatisfy(c -> assertThat(c.memberArtifactIds().size()).isLessThanOrEqualTo(3));
    }

    @Test
    void noDiagnosticWhenNothingDropped() {
        Map<String, String> raw = new LinkedHashMap<>();
        comp(raw, "comp1", "a", "b", "c");
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        put(adj, "a", "b", 0.6);
        put(adj, "b", "c", 0.6);

        ClusteringGraph g = graph(adj, Set.copyOf(raw.keySet()));
        List<Diagnostic> diags = new ArrayList<>();
        processor.process(raw, g, DROP, kinds(raw), null, "gen", diags::add);

        assertThat(diags).noneMatch(d -> "clustering.orphans_dropped".equals(d.code()));
    }

    // ---- helpers ----

    private static boolean bridgeOf(ClusterPostProcessor.Result r, String artifactId) {
        return r.clusters().stream().anyMatch(c -> c.bridgeArtifactIds().contains(artifactId));
    }

    private static List<String> bridgeIdsForClusterContaining(ClusterPostProcessor.Result r, String artifactId) {
        return r.clusters().stream()
                .filter(c -> c.memberArtifactIds().contains(artifactId))
                .findFirst()
                .map(c -> new ArrayList<>(c.bridgeArtifactIds()))
                .orElse(new ArrayList<>());
    }
}
