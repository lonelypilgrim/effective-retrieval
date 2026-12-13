package io.effective.retrieval.cluster.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 444 (GPH-01, FR-001/FR-002/FR-007): lineage follows the prior↔current overlap graph.
 * <ul>
 *   <li>One prior → several currents is a SPLIT.
 *   <li>Several priors → one current is a MERGE, with one entry per prior.
 *   <li>One-to-one is STABLE when Jaccard is at least 0.65, otherwise DRIFT.
 *   <li>A current with no prior is NEW.
 * </ul>
 * Prior-driven entries come first, ordered by their first successor's current position (ties in prior
 * order); then one pass over currents emits MERGE and NEW entries, interleaved.
 *
 * <p>Every expectation is an exact, order-sensitive list. Current ids are content hashes, so they
 * are looked up from the result by an entrypoint each cluster owns, and current order is read from
 * the result.
 */
class ClusterLineageSemanticsTest {
    private static final ClusteringConfig CONFIG = ClusteringConfig.defaults();
    private final ClusterPostProcessor processor = new ClusterPostProcessor();
    private final ClusterIdGenerator jaccard = new ClusterIdGenerator();

    private static ClusterRecord prior(String id, List<String> entrypoints) {
        return new ClusterRecord(id, id, id, entrypoints, List.of(), entrypoints,
                Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                "hash-" + id, "gen-prior", List.of());
    }

    private static ClusterSnapshot snapshot(ClusterRecord... clusters) {
        return new ClusterSnapshot("cluster-snapshot.v1", "gen-prior", clusters.length, 0, List.of(clusters), Map.of());
    }

    /** Components keyed by name: action members become entrypoints, two fillers pad to the minimum size. */
    private static final class Fixture {
        final Map<String, String> raw = new LinkedHashMap<>();
        final Map<String, String> kinds = new LinkedHashMap<>();

        Fixture component(String name, String... actions) {
            for (String action : actions) {
                raw.put(action, name);
                kinds.put(action, "struts.action");
            }
            for (String filler : List.of(name + "-f1", name + "-f2")) {
                raw.put(filler, name);
                kinds.put(filler, "java.class");
            }
            return this;
        }

        ClusterPostProcessor.Result run(ClusterPostProcessor processor, ClusterSnapshot previous) {
            Map<String, Map<String, Double>> adjacency = new LinkedHashMap<>();
            raw.keySet().forEach(id -> adjacency.put(id, Map.of()));
            return processor.process(raw, new ClusteringGraph(adjacency, Set.of(), Set.copyOf(raw.keySet())),
                    CONFIG, kinds, previous, "gen-cur");
        }
    }

    /** The current cluster that owns {@code entrypoint}. */
    private static ClusterRecord current(ClusterPostProcessor.Result result, String entrypoint) {
        return result.clusters().stream().filter(c -> c.entrypointArtifactIds().contains(entrypoint))
                .findFirst().orElseThrow(() -> new AssertionError("no current cluster owns " + entrypoint));
    }

    /** Ids of {@code currents} in the result's cluster order (the order FR-002 lists successors in). */
    private static List<String> inCurrentOrder(ClusterPostProcessor.Result result, ClusterRecord... currents) {
        List<ClusterRecord> list = new ArrayList<>(List.of(currents));
        list.sort(Comparator.comparingInt(result.clusters()::indexOf));
        return list.stream().map(ClusterRecord::id).toList();
    }

    private double j(ClusterRecord prior, ClusterRecord current) {
        return jaccard.jaccard(Set.copyOf(prior.entrypointArtifactIds()), Set.copyOf(current.entrypointArtifactIds()));
    }

    @Test
    void onePriorThatBecameTwoCurrentsIsASplit() {
        ClusterRecord p = prior("P", List.of("m1", "m2"));
        ClusterPostProcessor.Result result = new Fixture().component("a", "m1", "p1").component("b", "m2", "p2")
                .run(processor, snapshot(p));
        ClusterRecord a = current(result, "m1");
        ClusterRecord b = current(result, "m2");

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P", inCurrentOrder(result, a, b), "SPLIT", Math.max(j(p, a), j(p, b))));
    }

    @Test
    void twoPriorsThatBecameOneCurrentAreAMergeWithOneEntryPerPrior() {
        ClusterRecord p5 = prior("P5", List.of("a1", "a2"));
        ClusterRecord p6 = prior("P6", List.of("b1", "b2"));
        ClusterPostProcessor.Result result = new Fixture().component("c", "a1", "a2", "b1", "b2")
                .run(processor, snapshot(p5, p6));
        ClusterRecord c = current(result, "a1");

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P5", List.of(c.id()), "MERGE", j(p5, c)),
                new ClusterLineageEntry("P6", List.of(c.id()), "MERGE", j(p6, c)));
    }

    @Test
    void aOneToOneWeakOverlapIsDriftNotSplit() {
        ClusterRecord p2 = prior("P2", List.of("t1", "t2", "t3", "t4"));
        ClusterPostProcessor.Result result = new Fixture().component("c2", "t1", "t2", "x1", "x2")
                .run(processor, snapshot(p2));
        ClusterRecord c2 = current(result, "t1");
        assertThat(j(p2, c2)).as("sabotage applied: below the 0.65 STABLE threshold").isLessThan(0.65);

        assertThat(result.lineageEntries()).containsExactly(new ClusterLineageEntry("P2", List.of(c2.id()), "DRIFT",
                j(p2, c2)));
    }

    @Test
    void aOneToOneStrongOverlapIsStableAndAnUnmatchedCurrentIsNew() {
        ClusterRecord p1 = prior("P1", List.of("s1", "s2", "s3", "s4"));
        ClusterPostProcessor.Result result = new Fixture().component("c1", "s1", "s2", "s3", "s4")
                .component("c3", "z1", "z2").run(processor, snapshot(p1));
        ClusterRecord c1 = current(result, "s1");
        ClusterRecord c3 = current(result, "z1");

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P1", List.of(c1.id()), "STABLE", 1.0),
                new ClusterLineageEntry(null, List.of(c3.id()), "NEW", 0.0));
    }

    @Test
    void aManyToManyComponentReportsTheSplitAndEveryMergeAndDropsNothing() {
        // P splits into C1 and C2; C2 also takes Q.
        ClusterRecord p = prior("P", List.of("a1", "a2"));
        ClusterRecord q = prior("Q", List.of("b1"));
        ClusterPostProcessor.Result result = new Fixture().component("c1", "a1", "x1").component("c2", "a2", "b1")
                .run(processor, snapshot(p, q));
        ClusterRecord c1 = current(result, "a1");
        ClusterRecord c2 = current(result, "a2");

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P", inCurrentOrder(result, c1, c2), "SPLIT", Math.max(j(p, c1), j(p, c2))),
                new ClusterLineageEntry("P", List.of(c2.id()), "MERGE", j(p, c2)),
                new ClusterLineageEntry("Q", List.of(c2.id()), "MERGE", j(q, c2)));
    }

    @Test
    void aVanishedPriorEmitsNothingAndNoPriorSnapshotMakesEverythingNew() {
        ClusterPostProcessor.Result vanished = new Fixture().component("c", "s1").run(processor,
                snapshot(prior("GONE", List.of("g1"))));
        assertThat(vanished.lineageEntries()).containsExactly(
                new ClusterLineageEntry(null, List.of(current(vanished, "s1").id()), "NEW", 0.0));

        ClusterPostProcessor.Result emptyPrior = new Fixture().component("c", "s1").run(processor,
                snapshot(prior("EMPTY", List.of())));
        assertThat(emptyPrior.lineageEntries()).containsExactly(
                new ClusterLineageEntry(null, List.of(current(emptyPrior, "s1").id()), "NEW", 0.0));

        ClusterPostProcessor.Result first = new Fixture().component("c", "s1").component("d", "s2").run(processor, null);
        assertThat(first.lineageEntries()).containsExactly(
                new ClusterLineageEntry(null, List.of(first.clusters().get(0).id()), "NEW", 0.0),
                new ClusterLineageEntry(null, List.of(first.clusters().get(1).id()), "NEW", 0.0));
    }

    @Test
    void priorDrivenEntriesPrecedeCurrentDrivenEntries() {
        // A NEW current listed first in current order still trails every prior-driven entry.
        ClusterRecord p1 = prior("P1", List.of("s1", "s2"));
        ClusterPostProcessor.Result result = new Fixture().component("fresh", "w1", "w2").component("same", "s1", "s2")
                .run(processor, snapshot(p1));
        ClusterRecord fresh = current(result, "w1");
        ClusterRecord same = current(result, "s1");
        assertThat(inCurrentOrder(result, same, fresh)).as("sabotage applied: the NEW current sorts first")
                .containsExactly(fresh.id(), same.id());

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P1", List.of(same.id()), "STABLE", 1.0),
                new ClusterLineageEntry(null, List.of(fresh.id()), "NEW", 0.0));
    }

    @Test
    void aSplitScoresItsBestSuccessor() {
        ClusterRecord p = prior("P", List.of("a1", "a2", "a3"));
        ClusterPostProcessor.Result result = new Fixture().component("big", "a1", "a2").component("small", "a3", "b1")
                .run(processor, snapshot(p));
        ClusterRecord big = current(result, "a1");
        ClusterRecord small = current(result, "a3");
        assertThat(j(p, big)).as("sabotage applied: unequal successor overlaps").isNotEqualTo(j(p, small));

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P", inCurrentOrder(result, big, small), "SPLIT", Math.max(j(p, big), j(p, small))));
    }

    @Test
    void aJaccardOfExactlyTheThresholdIsStable() {
        List<String> shared = new ArrayList<>();
        for (int i = 1; i <= 13; i++) {
            shared.add("e" + i);
        }
        List<String> priorEntrypoints = new ArrayList<>(shared);
        for (int i = 1; i <= 7; i++) {
            priorEntrypoints.add("q" + i);
        }
        ClusterRecord p = prior("P", priorEntrypoints);
        ClusterPostProcessor.Result result = new Fixture().component("c", shared.toArray(String[]::new))
                .run(processor, snapshot(p));
        ClusterRecord c = current(result, "e1");
        assertThat(j(p, c)).as("sabotage applied: J is exactly 13/20").isEqualTo(0.65);

        assertThat(result.lineageEntries()).containsExactly(new ClusterLineageEntry("P", List.of(c.id()), "STABLE", 0.65));
    }

    @Test
    void aSharedEntrypointAcrossPriorsReachesEveryPrior() {
        // Robustness (FR-001): the disjoint-entrypoint invariant is violated ON PURPOSE. Two priors both
        // hold e1, so the current overlaps both. On invariant-respecting input, keeping only the first
        // prior per entrypoint would be equivalent; here it would silently drop P_second.
        ClusterRecord first = prior("P_first", List.of("e1", "f1"));
        ClusterRecord second = prior("P_second", List.of("e1", "g1"));
        ClusterPostProcessor.Result result = new Fixture().component("c", "e1", "h1").run(processor,
                snapshot(first, second));
        ClusterRecord c = current(result, "e1");

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P_first", List.of(c.id()), "MERGE", j(first, c)),
                new ClusterLineageEntry("P_second", List.of(c.id()), "MERGE", j(second, c)));
    }

    @Test
    void currentDrivenMergeAndNewEntriesInterleaveInCurrentOrder() {
        // Current order (by first sorted member): fresh, merged, late, same. Prior-driven STABLE comes first;
        // then ONE pass over currents emits NEW(fresh), both MERGEs for merged, NEW(late).
        ClusterRecord p5 = prior("P5", List.of("a1"));
        ClusterRecord p6 = prior("P6", List.of("b1"));
        ClusterRecord pz = prior("PZ", List.of("z1", "z2"));
        ClusterPostProcessor.Result result = new Fixture().component("a-fresh", "w1").component("m", "a1", "b1")
                .component("late", "y1").component("z", "z1", "z2").run(processor, snapshot(p5, p6, pz));
        ClusterRecord fresh = current(result, "w1");
        ClusterRecord merged = current(result, "a1");
        ClusterRecord late = current(result, "y1");
        ClusterRecord same = current(result, "z1");
        assertThat(inCurrentOrder(result, same, late, merged, fresh)).as("sabotage applied: fixture current order")
                .containsExactly(fresh.id(), merged.id(), late.id(), same.id());

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("PZ", List.of(same.id()), "STABLE", 1.0),
                new ClusterLineageEntry(null, List.of(fresh.id()), "NEW", 0.0),
                new ClusterLineageEntry("P5", List.of(merged.id()), "MERGE", j(p5, merged)),
                new ClusterLineageEntry("P6", List.of(merged.id()), "MERGE", j(p6, merged)),
                new ClusterLineageEntry(null, List.of(late.id()), "NEW", 0.0));
    }

    @Test
    void priorDrivenEntriesFollowTheCurrentOrderOfTheirFirstSuccessor() {
        // Feature 430 holds the prior order fixed and lets current canonical order drive emission. Here the
        // prior order (P_late, P_early) is the reverse of the current order of their successors.
        ClusterRecord late = prior("P_late", List.of("y1", "y2"));
        ClusterRecord early = prior("P_early", List.of("b1", "b2"));
        ClusterPostProcessor.Result result = new Fixture().component("a", "b1", "b2").component("z", "y1", "y2")
                .run(processor, snapshot(late, early));
        ClusterRecord first = current(result, "b1");
        ClusterRecord second = current(result, "y1");
        assertThat(inCurrentOrder(result, second, first)).as("sabotage applied: fixture current order")
                .containsExactly(first.id(), second.id());

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P_early", List.of(first.id()), "STABLE", 1.0),
                new ClusterLineageEntry("P_late", List.of(second.id()), "STABLE", 1.0));
    }

    @Test
    void splitsSharingAFirstSuccessorKeepPriorOrder() {
        // P_a and P_b both split, and both have C1 as first successor: the tie goes to prior order. C1 is also
        // a MERGE of both, so the many-to-many rule reports it again in the current pass.
        ClusterRecord pa = prior("P_a", List.of("a1", "a2"));
        ClusterRecord pb = prior("P_b", List.of("b1", "b2"));
        ClusterPostProcessor.Result result = new Fixture().component("c1", "a1", "b1").component("c2", "a2")
                .component("c3", "b2").run(processor, snapshot(pa, pb));
        ClusterRecord c1 = current(result, "a1");
        ClusterRecord c2 = current(result, "a2");
        ClusterRecord c3 = current(result, "b2");
        assertThat(inCurrentOrder(result, c3, c2, c1)).as("sabotage applied: fixture current order")
                .containsExactly(c1.id(), c2.id(), c3.id());

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P_a", List.of(c1.id(), c2.id()), "SPLIT", Math.max(j(pa, c1), j(pa, c2))),
                new ClusterLineageEntry("P_b", List.of(c1.id(), c3.id()), "SPLIT", Math.max(j(pb, c1), j(pb, c3))),
                new ClusterLineageEntry("P_a", List.of(c1.id()), "MERGE", j(pa, c1)),
                new ClusterLineageEntry("P_b", List.of(c1.id()), "MERGE", j(pb, c1)));
    }

    @Test
    void aSplitWhoseFirstSuccessorSortsLaterFollowsAStableAcrossEventTypes() {
        // Prior order (P_split, P_stable) is the reverse of the current order of their first successors.
        ClusterRecord split = prior("P_split", List.of("k1", "k2"));
        ClusterRecord stable = prior("P_stable", List.of("s1", "s2"));
        ClusterPostProcessor.Result result = new Fixture().component("a", "s1", "s2").component("x", "k1")
                .component("y", "k2").run(processor, snapshot(split, stable));
        ClusterRecord a = current(result, "s1");
        ClusterRecord x = current(result, "k1");
        ClusterRecord y = current(result, "k2");
        assertThat(inCurrentOrder(result, y, x, a)).as("sabotage applied: fixture current order")
                .containsExactly(a.id(), x.id(), y.id());

        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P_stable", List.of(a.id()), "STABLE", 1.0),
                new ClusterLineageEntry("P_split", List.of(x.id(), y.id()), "SPLIT", Math.max(j(split, x), j(split, y))));
    }

    @Test
    void duplicateEntrypointIdsInAPriorCountOnce() {
        ClusterRecord p = prior("P", List.of("e1", "e1", "f1"));
        ClusterPostProcessor.Result result = new Fixture().component("c1", "e1", "x1").component("c2", "f1", "x2")
                .run(processor, snapshot(p));
        ClusterRecord c1 = current(result, "e1");
        ClusterRecord c2 = current(result, "f1");

        // Over sets, {e1,f1} vs {e1,x1} is 1/3; a list-based count would differ.
        assertThat(result.lineageEntries()).containsExactly(
                new ClusterLineageEntry("P", inCurrentOrder(result, c1, c2), "SPLIT", 1.0 / 3.0));
    }
}
