package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.link;
import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Feature 492 (research R4, SC-001 at unit scale): over seeded random graphs, the walk with leaf links equals an
 * independent oracle built from the walk without them. The oracle keeps every row of the walk without leaf links
 * and adds each leaf source {@code s} at {@code min(d + 1)} over its leaf links into the origin ({@code d = 0}) or
 * into a node expanded at {@code d < maxDepth}; an unmarked row at a distance no greater wins. So the rows without
 * leaf links are a subset, never farther and byte-identical at equal distance, and the result does not depend on
 * link order. The cases where a leaf row was actually added are counted, so the property cannot pass vacuously.
 *
 * <p>Order independence holds by construction: {@code sortedLinks} totally orders each scan's links (the generator
 * never makes two links with one source, target and type), so the three shuffles check the snapshot build, not the
 * walk's tie-breaking. The tie in both scan orders is pinned by {@code ExactLeafRuleTest}.
 */
class ExactLeafRuleSupersetPropertyTest {

    private static final String REF = "references_type";
    private static final int CASES = 600;

    private final GraphTraversalService traversal = new GraphTraversalService();

    private static String node(int i) {
        return String.format("java.class:p.N%02d", i);
    }

    private static Link leaf(String source, String target) {
        return link(source, target, REF, Map.of("defaultWalk", "leaf", "sites", List.of("field"),
                "members", List.of(source + "#m")));
    }

    @Test
    void theLeafWalkIsTheOracleOverRandomGraphs() {
        Random random = new Random(492);
        int grown = 0;
        int leafRows = 0;
        for (int c = 0; c < CASES; c++) {
            int n = 4 + random.nextInt(10);
            int maxDepth = 1 + random.nextInt(4);
            String origin = node(0);
            List<Link> plain = new ArrayList<>();
            List<Link> leaves = new ArrayList<>();
            for (int s = 0; s < n; s++) {
                for (int t = 0; t < n; t++) {
                    if (s == t) {
                        continue;
                    }
                    int roll = random.nextInt(100);
                    if (roll < 12) {
                        plain.add(link(node(s), node(t), roll < 6 ? "extends" : "uses"));
                    } else if (roll < 24) {
                        leaves.add(leaf(node(s), node(t)));
                    }
                }
            }
            ImpactTraversalResult without = traversal.findImpacted(snapshot(plain.toArray(Link[]::new)), origin,
                    maxDepth);

            // The oracle: expanded nodes (the origin at 0 and every row short of maxDepth) and their leaf sources.
            Map<String, Integer> expanded = new HashMap<>();
            expanded.put(origin, 0);
            Map<String, ImpactHop> expected = new HashMap<>();
            for (ImpactHop hop : without.hops()) {
                expected.put(hop.artifactId(), hop);
                if (hop.hopDistance() < maxDepth) {
                    expanded.put(hop.artifactId(), hop.hopDistance());
                }
            }
            Map<String, Integer> leafDistance = new HashMap<>();
            for (Link l : leaves) {
                Integer d = expanded.get(l.targetId());
                if (d != null && !l.sourceId().equals(origin)) {
                    leafDistance.merge(l.sourceId(), d + 1, Math::min);
                }
            }
            int added = 0;
            for (Map.Entry<String, Integer> entry : leafDistance.entrySet()) {
                ImpactHop unmarked = expected.get(entry.getKey());
                if (unmarked == null || entry.getValue() < unmarked.hopDistance()) {
                    if (unmarked == null) {
                        added++;
                    }
                    String s = entry.getKey();
                    expected.put(s, new ImpactHop(s, "", "", entry.getValue(), REF, null, Confidence.EXACT, null,
                            List.of("field"), List.of(s + "#m")));
                }
            }
            List<ImpactHop> oracle = new ArrayList<>(expected.values());
            oracle.sort(Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId));

            List<ImpactHop> first = null;
            for (int order = 0; order < 3; order++) {
                List<Link> all = new ArrayList<>(plain);
                all.addAll(leaves);
                Collections.shuffle(all, new Random(c * 31L + order));
                ImpactTraversalResult with = traversal.findImpacted(snapshot(all.toArray(Link[]::new)), origin,
                        maxDepth);

                assertThat(with.hops()).as("case %d order %d", c, order).containsExactlyElementsOf(oracle);
                assertThat(with.cycleDetected()).as("case %d", c).isEqualTo(without.cycleDetected());
                if (first == null) {
                    first = with.hops();
                } else {
                    assertThat(with.hops()).as("case %d order-independence", c).isEqualTo(first);
                }
            }
            // The guarantee, stated directly: every row without leaf links is kept, never farther, same bytes
            // at equal distance.
            Map<String, ImpactHop> withById = new HashMap<>();
            first.forEach(hop -> withById.put(hop.artifactId(), hop));
            for (ImpactHop hop : without.hops()) {
                ImpactHop kept = withById.get(hop.artifactId());
                assertThat(kept).as("case %d %s", c, hop.artifactId()).isNotNull();
                assertThat(kept.hopDistance()).isLessThanOrEqualTo(hop.hopDistance());
                if (kept.hopDistance() == hop.hopDistance()) {
                    assertThat(kept).isEqualTo(hop);
                }
            }
            if (added > 0) {
                grown++;
                assertThat(first.size()).isGreaterThan(without.hops().size());
            }
            leafRows += added;
        }
        // Non-vacuity (pre-impl gate I3): leaf rows were added in many cases, not a handful.
        assertThat(grown).isGreaterThanOrEqualTo(100);
        assertThat(leafRows).isGreaterThan(grown);
    }

    /**
     * Diff gate I1: the same guarantee for {@code impact}'s roll-up (a type and 1-3 declared members). Every row of
     * the roll-up without leaf links is kept, never farther, and byte-identical at an equal distance, including its
     * {@code viaMember}. {@code displaced} counts the rows where a leaf row of some element competed at that distance,
     * so the property is not vacuous.
     */
    @Test
    void theRollUpKeepsEveryRowWithoutLeafLinksOverRandomGraphs() {
        Random random = new Random(4921);
        int contested = 0;
        for (int c = 0; c < CASES; c++) {
            int n = 6 + random.nextInt(10);
            int maxDepth = 2 + random.nextInt(3);
            int memberCount = 1 + random.nextInt(3);
            String origin = node(0);
            List<String> members = new ArrayList<>();
            List<Link> plain = new ArrayList<>();
            for (int m = 1; m <= memberCount; m++) {
                members.add(node(m));
                plain.add(link(origin, node(m), "declares"));
            }
            List<Link> leaves = new ArrayList<>();
            for (int s = 0; s < n; s++) {
                for (int t = 0; t < n; t++) {
                    if (s == t || s == 0 && t <= memberCount) {
                        continue;
                    }
                    int roll = random.nextInt(100);
                    if (roll < 14) {
                        plain.add(link(node(s), node(t), roll < 7 ? "extends" : "uses"));
                    } else if (roll < 26) {
                        leaves.add(leaf(node(s), node(t)));
                    }
                }
            }
            List<Link> all = new ArrayList<>(plain);
            all.addAll(leaves);
            ImpactTraversalResult without = traversal.findImpactedRolledUp(snapshot(plain.toArray(Link[]::new)),
                    origin, members, maxDepth, 10_000, java.util.Set.of(), false, null);
            ImpactTraversalResult with = traversal.findImpactedRolledUp(snapshot(all.toArray(Link[]::new)), origin,
                    members, maxDepth, 10_000, java.util.Set.of(), false, null);

            Map<String, ImpactHop> withById = new HashMap<>();
            with.hops().forEach(hop -> withById.put(hop.artifactId(), hop));
            for (ImpactHop hop : without.hops()) {
                ImpactHop kept = withById.get(hop.artifactId());
                assertThat(kept).as("case %d %s", c, hop.artifactId()).isNotNull();
                assertThat(kept.hopDistance()).as("case %d %s", c, hop.artifactId())
                        .isLessThanOrEqualTo(hop.hopDistance());
                if (kept.hopDistance() == hop.hopDistance()) {
                    assertThat(kept).as("case %d %s", c, hop.artifactId()).isEqualTo(hop);
                    boolean leafCompeted = leaves.stream().anyMatch(l -> l.sourceId().equals(hop.artifactId()));
                    if (leafCompeted) {
                        contested++;
                    }
                }
            }
        }
        assertThat(contested).isGreaterThanOrEqualTo(100);
    }
}
