package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.link;
import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.snapshot;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 492 (research R4, contracts/link-and-walk.md "Walk"): the exact leaf rule. On the unscoped reverse walk a
 * {@code defaultWalk: leaf} link adds its source as a row one step beyond the node it points at, and never changes
 * which nodes are expanded or at which distance. Each test pins the exact hop list as (id, distance, linkType).
 */
class ExactLeafRuleTest {

    private static final String O = "java.class:p.O";
    private static final String REF = "references_type";
    private static final int ROOMY = 1_000;

    private final GraphTraversalService traversal = new GraphTraversalService();

    private static Link leaf(String source, String target) {
        return link(source, target, REF, Map.of("defaultWalk", "leaf", "sites", List.of("field"),
                "members", List.of(source + "#m")));
    }

    private static List<Tuple> rows(ImpactTraversalResult result) {
        return result.hops().stream().map(h -> tuple(h.artifactId(), h.hopDistance(), h.linkType())).toList();
    }

    private ImpactTraversalResult walk(GraphSnapshot graph, int depth) {
        return traversal.findImpacted(graph, O, depth);
    }

    @Test
    @DisplayName("a leaf source is a row at d + 1, carries its sites and members, and is not expanded")
    void aLeafSourceIsARowButNotExpanded() {
        String l = "java.class:p.L";
        GraphSnapshot graph = snapshot(leaf(l, O), link("java.class:p.X", l, "extends"));

        ImpactTraversalResult result = walk(graph, 3);

        // Without the rule X would be a row at 2: L is a dependent, its own dependents are not walked.
        assertThat(rows(result)).containsExactly(tuple(l, 1, REF));
        ImpactHop hop = result.hops().getFirst();
        assertThat(hop.linkSites()).containsExactly("field");
        assertThat(hop.linkMembers()).containsExactly(l + "#m");
        assertThat(result.leafRows()).containsExactly(l);
    }

    @Test
    @DisplayName("a leaf row closer than the unmarked path wins the row; expansion still runs from the unmarked one")
    void aCloserLeafRowAndTheUnmarkedExpansion() {
        String a = "java.class:p.A";
        String b = "java.class:p.B";
        String l = "java.class:p.L";
        String y = "java.class:p.Y";
        GraphSnapshot graph = snapshot(leaf(l, O), link(a, O, "extends"), link(b, a, "extends"),
                link(l, b, "extends"), link(y, l, "extends"));

        ImpactTraversalResult result = walk(graph, 5);

        // L is expanded at 3 (O <- A <- B <- L), so Y is at 4; L's row is the leaf row at 1, once.
        assertThat(rows(result)).containsExactly(tuple(a, 1, "extends"), tuple(l, 1, REF), tuple(b, 2, "extends"),
                tuple(y, 4, "extends"));
        // L's served row is the leaf row, so it is a leaf row even though L was also expanded (diff gate I1).
        assertThat(result.leafRows()).containsExactly(l);
    }

    @Test
    @DisplayName("an equal-distance tie keeps the unmarked row, whichever link sorts first")
    void aTieKeepsTheUnmarkedRow() {
        String l = "java.class:p.L";
        // "extends" sorts before "references_type", "uses" after it: both scan orders.
        for (String type : List.of("extends", "uses")) {
            GraphSnapshot graph = snapshot(leaf(l, O), link(l, O, type));

            ImpactTraversalResult result = walk(graph, 2);

            assertThat(rows(result)).as(type).containsExactly(tuple(l, 1, type));
            assertThat(result.hops().getFirst().linkMembers()).as(type).isNull();
            assertThat(result.leafRows()).as(type).isEmpty();
        }
        // A tie away from the origin ring: L is a leaf of A (A at 1) and an unmarked dependent of B (B at 1).
        String a = "java.class:p.A";
        String b = "java.class:p.B";
        GraphSnapshot deeper = snapshot(link(a, O, "extends"), link(b, O, "extends"), leaf(l, a),
                link(l, b, "uses"));
        assertThat(rows(walk(deeper, 3))).containsExactly(tuple(a, 1, "extends"), tuple(b, 1, "extends"),
                tuple(l, 2, "uses"));
    }

    @Test
    @DisplayName("the origin and the roll-up origin set never become leaf rows")
    void originSetSourcesAreSkipped() {
        String a = "java.class:p.A";
        GraphSnapshot graph = snapshot(link(a, O, "extends"), leaf(O, a));

        assertThat(rows(walk(graph, 3))).containsExactly(tuple(a, 1, "extends"));

        String t = "java.class:p.T";
        String member = "java.method:p.T#m()";
        String s = "java.class:p.S";
        GraphSnapshot rolled = snapshot(link(t, member, "declares"), link(s, t, "extends"), leaf(member, s));
        ImpactTraversalResult result = traversal.findImpactedRolledUp(rolled, t, List.of(member), 3, ROOMY, Set.of(),
                false, null);
        assertThat(rows(result)).containsExactly(tuple(s, 1, "extends"));
    }

    @Test
    @DisplayName("a budget refusal drops only that leaf source and sets budgetExhausted")
    void aBudgetRefusalDropsTheLeafSource() {
        String l1 = "java.class:p.L1";
        String l2 = "java.class:p.L2";
        GraphSnapshot graph = snapshot(leaf(l1, O), leaf(l2, O));

        ImpactTraversalResult bounded = traversal.findImpactedPolymorphic(graph, O, 2, 2, Set.of(), false, null,
                false);
        ImpactTraversalResult roomy = traversal.findImpactedPolymorphic(graph, O, 2, ROOMY, Set.of(), false, null,
                false);

        assertThat(rows(bounded)).containsExactly(tuple(l1, 1, REF));
        assertThat(bounded.budgetExhausted()).isTrue();
        assertThat(bounded.nodesVisited()).isEqualTo(2);
        assertThat(rows(roomy)).containsExactly(tuple(l1, 1, REF), tuple(l2, 1, REF));
        assertThat(roomy.budgetExhausted()).isFalse();
    }

    @Test
    @DisplayName("leaf edges never enter cycle detection; an unmarked cycle still does")
    void leafEdgesAreNotCycleEdges() {
        String a = "java.class:p.A";
        String b = "java.class:p.B";
        GraphSnapshot leafCycle = snapshot(link(a, O, "extends"), link(b, a, "extends"), leaf(a, b));
        GraphSnapshot realCycle = snapshot(link(a, O, "extends"), link(b, a, "extends"), link(a, b, "extends"));

        ImpactTraversalResult leafResult = walk(leafCycle, 3);
        assertThat(rows(leafResult)).containsExactly(tuple(a, 1, "extends"), tuple(b, 2, "extends"));
        assertThat(leafResult.cycleDetected()).isFalse();
        assertThat(walk(realCycle, 3).cycleDetected()).isTrue();
    }

    @Test
    @DisplayName("a scoped walk naming the link type crosses and expands it, carrying linkMembers")
    void aScopedWalkCrossesLeafLinks() {
        String l = "java.class:p.L";
        String x = "java.class:p.X";
        GraphSnapshot graph = snapshot(leaf(l, O), link(x, l, "extends"));

        ImpactTraversalResult result = traversal.findImpacted(graph, O, 3, Set.of(REF, "extends"));

        assertThat(rows(result)).containsExactly(tuple(l, 1, REF), tuple(x, 2, "extends"));
        assertThat(result.hops().getFirst().linkMembers()).containsExactly(l + "#m");
        assertThat(result.leafRows()).isEmpty();
    }

    @Test
    @DisplayName("roll-up: a member element's unmarked row beats the origin element's leaf row at equal distance")
    void rollUpTiePrefersTheUnmarkedRow() {
        String t = "java.class:p.T";
        String member = "java.method:p.T#m()";
        String d = "java.class:p.D";
        GraphSnapshot graph = snapshot(link(t, member, "declares"), leaf(d, t), link(d, member, "uses"));

        ImpactTraversalResult result = traversal.findImpactedRolledUp(graph, t, List.of(member), 2, ROOMY, Set.of(),
                false, null);

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType,
                ImpactHop::viaMember, ImpactHop::linkMembers).containsExactly(tuple(d, 1, "uses", member, null));
        assertThat(result.leafRows()).isEmpty();

        // With only the leaf link, the origin's leaf row stands, with its members, and stays a leaf row.
        GraphSnapshot leafOnlyGraph = snapshot(link(t, member, "declares"), leaf(d, t));
        ImpactTraversalResult alone = traversal.findImpactedRolledUp(leafOnlyGraph, t, List.of(member), 2, ROOMY,
                Set.of(), false, null);
        assertThat(alone.hops()).extracting(ImpactHop::artifactId, ImpactHop::linkType, ImpactHop::viaMember,
                ImpactHop::linkMembers).containsExactly(tuple(d, REF, null, List.of(d + "#m")));
        assertThat(alone.leafRows()).containsExactly(d);
    }

    @Test
    @DisplayName("roll-up: an unmarked row replaces a leaf row that only beat its own walk's farther unmarked row")
    void rollUpTieReplacesALeafRowThatWonOnDistanceInItsOwnWalk() {
        String t = "java.class:p.T";
        String m = "java.method:p.T#m()";
        String a = "java.class:p.A";
        String b = "java.class:p.B";
        String c = "java.class:p.C";
        String s = "java.class:p.S";
        String x = "java.method:p.S#x()";
        // T's walk: S is a leaf of A at 2 and unmarked at 3 (T <- C <- B <- S), so its row is the leaf row.
        // m's walk: S is unmarked at 2 (m <- S#x <- S). The roll-up must serve m's row, as it would without the leaf.
        GraphSnapshot graph = snapshot(link(t, m, "declares"), link(a, t, "extends"), leaf(s, a),
                link(c, t, "extends"), link(b, c, "uses"), link(s, b, "uses"), link(x, m, "calls"),
                link(s, x, "declares"));

        ImpactTraversalResult result = traversal.findImpactedRolledUp(graph, t, List.of(m), 3, ROOMY, Set.of(),
                false, null);

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType,
                ImpactHop::viaMember).containsExactly(tuple(a, 1, "extends", null), tuple(c, 1, "extends", null),
                tuple(x, 1, "calls", m), tuple(b, 2, "uses", null), tuple(s, 2, "declares", m));
        assertThat(result.leafRows()).isEmpty();
    }

    @Test
    @DisplayName("roll-up: a later element's leaf row never replaces an earlier element's leaf row at equal distance")
    void rollUpKeepsTheFirstLeafRowAgainstALaterLeafRow() {
        String t = "java.class:p.T";
        String m1 = "java.method:p.T#a()";
        String m2 = "java.method:p.T#b()";
        String d = "java.class:p.D";
        // Elements run origin, a(), b(): the origin's leaf row stands against a()'s leaf row (same distance);
        // b()'s unmarked row then replaces it and clears the leaf-row mark.
        GraphSnapshot leaves = snapshot(link(t, m1, "declares"), link(t, m2, "declares"), leaf(d, t), leaf(d, m1));
        ImpactTraversalResult kept = traversal.findImpactedRolledUp(leaves, t, List.of(m1, m2), 2, ROOMY, Set.of(),
                false, null);
        assertThat(kept.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType,
                ImpactHop::viaMember).containsExactly(tuple(d, 1, REF, null));
        assertThat(kept.leafRows()).containsExactly(d);

        GraphSnapshot then = snapshot(link(t, m1, "declares"), link(t, m2, "declares"), leaf(d, t), leaf(d, m1),
                link(d, m2, "uses"));
        ImpactTraversalResult replaced = traversal.findImpactedRolledUp(then, t, List.of(m1, m2), 2, ROOMY,
                Set.of(), false, null);
        assertThat(replaced.hops()).extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType,
                ImpactHop::viaMember).containsExactly(tuple(d, 1, "uses", m2));
        assertThat(replaced.leafRows()).isEmpty();
    }

    @Test
    @DisplayName("the polymorphic walk forwards leafRows minus the ids the union reports")
    void polymorphicWalkForwardsLeafRowsMinusUnionMembers() {
        String origin = "java.method:p.O#m()";
        String sup = "java.method:p.S#m()";
        String l = "java.class:p.L";
        // origin overrides S#m: the IMPACT union reports the UP super; S#m is also (contrivedly) a leaf source.
        GraphSnapshot graph = snapshot(link(origin, sup, "overrides"), leaf(sup, origin), leaf(l, origin));

        ImpactTraversalResult result = traversal.findImpactedPolymorphic(graph, origin, 2, ROOMY, Set.of(), false,
                null, false);

        assertThat(result.hops()).extracting(ImpactHop::artifactId, ImpactHop::linkType)
                .containsExactly(tuple(l, REF), tuple(sup, "overrides"));
        assertThat(result.leafRows()).containsExactly(l);
    }

    @Test
    @DisplayName("a leaf link marked on a non-impact walk is ordinary: DefaultWalkPolicy.counts is true")
    void leafCountsEverywhereElse() {
        assertThat(DefaultWalkPolicy.counts(leaf("a", "b"), false)).isTrue();
        assertThat(DefaultWalkPolicy.leaf(leaf("a", "b"))).isTrue();
        assertThat(Confidence.EXACT).isEqualTo(leaf("a", "b").confidence());
    }
}
