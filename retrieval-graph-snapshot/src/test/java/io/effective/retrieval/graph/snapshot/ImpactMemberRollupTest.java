package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 411 (ROADMAP #329): {@code impact} on a type rolls up its declared members. Each test pins
 * the exact ordered hop list as (id, hopDistance, linkType, confidence, viaMember), per TQ-003.
 */
class ImpactMemberRollupTest {
    private static final String T = "java.class:p.T";
    private static final String A = "java.method:p.T#a()";
    private static final String B = "java.method:p.T#b()";
    private static final String CTOR = "java.constructor:p.T#<init>()";
    private static final String S = "java.class:p.S";
    private static final int ROOMY = 1_000;
    private static final CallsFacetPolicy SERVED_POLICY = new CallsFacetPolicy(false, false);

    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    void userStoryOneIndependentTest() {
        GraphSnapshot graph = snapshot(declares(A), declares(B), declares(CTOR),
                link("java.method:p.C1#use()", A, "calls"), link("java.method:p.C2#make()", CTOR, "calls"),
                link(S, T, "extends"), link(A, B, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A, B, CTOR), 1, ROOMY);

        assertThat(rows(result)).containsExactly(
                tuple(S, 1, "extends", Confidence.EXACT, null),
                tuple("java.method:p.C1#use()", 1, "calls", Confidence.EXACT, A),
                tuple("java.method:p.C2#make()", 1, "calls", Confidence.EXACT, CTOR));
        assertThat(result.cycleDetected()).isFalse();
        assertThat(result.budgetExhausted()).isFalse();
        // T, S, CTOR, C2, A, C1, B: the origin-set edges (declares, a -> b) admit nothing.
        assertThat(result.nodesVisited()).isEqualTo(7);
    }

    @Test
    void aCloserMemberWinsOverASmallerMemberId() {
        String d = "java.method:q.D#d()";
        String x = "java.method:q.X#x()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(x, A, "calls"), link(d, x, "calls"),
                link(d, B, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A, B), 2, ROOMY);

        assertThat(rows(result)).containsExactly(
                tuple(d, 1, "calls", Confidence.EXACT, B),
                tuple(x, 1, "calls", Confidence.EXACT, A));
    }

    @Test
    void anEqualDistanceTieGoesToTheSmallestMemberIdWhateverTheInputOrder() {
        String d = "java.method:q.D#d()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(d, A, "calls"), link(d, B, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(B, A), 1, ROOMY);

        assertThat(rows(result)).containsExactly(tuple(d, 1, "calls", Confidence.EXACT, A));
    }

    @Test
    void theOriginWinsATieAgainstAMember() {
        GraphSnapshot graph = snapshot(declares(A), link(S, T, "extends"), link(S, A, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A), 1, ROOMY);

        assertThat(rows(result)).containsExactly(tuple(S, 1, "extends", Confidence.EXACT, null));
    }

    @Test
    void linksInsideTheOriginSetProduceNoHopAndSpendNoBudget() {
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(A, B, "calls"), link(B, A, "overrides"));

        ImpactTraversalResult result = rolled(graph, List.of(A, B), 3, ROOMY);

        assertThat(result.hops()).isEmpty();
        assertThat(result.cycleDetected()).isFalse();
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.nodesVisited()).isEqualTo(3);
    }

    @Test
    void anOverriddenSuperMethodIsADependencyOfTheTypeButADependentOfTheMember() {
        String sup = "java.method:p.Sup#a()";
        String top = "java.method:p.Top#a()";
        String c1 = "java.method:p.C1#use()";
        GraphSnapshot graph = snapshot(declares(A), link(A, sup, "overrides"), link(sup, top, "overrides"),
                link(c1, A, "calls"));

        ImpactTraversalResult rolledUp = rolled(graph, List.of(A), 2, ROOMY);
        ImpactTraversalResult memberOrigin = traversal.findImpactedPolymorphic(graph, A, 2, ROOMY, Set.of(),
                false, SERVED_POLICY);

        assertThat(rows(rolledUp)).containsExactly(tuple(c1, 1, "calls", Confidence.EXACT, A));
        assertThat(rows(memberOrigin)).containsExactly(
                tuple(T, 1, "declares", Confidence.EXACT, null),
                tuple(c1, 1, "calls", Confidence.EXACT, null),
                tuple(sup, 1, "overrides", Confidence.EXACT, null),
                tuple(top, 2, "overrides", Confidence.EXACT, null));
    }

    @Test
    void aSuperMethodThatAlsoCallsTheMemberStaysAsACaller() {
        String sup = "java.method:p.Sup#a()";
        String iface = "java.method:p.Iface#a()";
        GraphSnapshot graph = snapshot(declares(A), link(A, sup, "overrides"), link(A, iface, "overrides"),
                link(iface, A, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A), 1, ROOMY);

        assertThat(rows(result)).containsExactly(tuple(iface, 1, "calls", Confidence.EXACT, A));
    }

    @Test
    void aSuperMethodTheBaseWalkReachesIsKeptAtTheBaseWalksDistance() {
        String sup = "java.method:p.Sup#a()";
        String x = "java.method:q.X#x()";
        GraphSnapshot graph = snapshot(declares(A), link(A, sup, "overrides"), link(sup, x, "calls"),
                link(x, A, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A), 2, ROOMY);

        assertThat(rows(result)).containsExactly(
                tuple(x, 1, "calls", Confidence.EXACT, A),
                tuple(sup, 2, "calls", Confidence.EXACT, A));
    }

    @Test
    void twoMembersReachingOneNodeIsNotACycle() {
        String n = "java.method:q.N#n()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(n, A, "calls"), link(n, B, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A, B), 3, ROOMY);

        assertThat(rows(result)).containsExactly(tuple(n, 1, "calls", Confidence.EXACT, A));
        assertThat(result.cycleDetected()).isFalse();
    }

    @Test
    void aRealCycleBehindOneMemberIsStillReported() {
        String x = "java.method:q.X#x()";
        String y = "java.method:q.Y#y()";
        GraphSnapshot graph = snapshot(declares(A), link(x, A, "calls"), link(y, x, "calls"), link(x, y, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A), 3, ROOMY);

        assertThat(rows(result)).containsExactly(
                tuple(x, 1, "calls", Confidence.EXACT, A),
                tuple(y, 2, "calls", Confidence.EXACT, A));
        assertThat(result.cycleDetected()).isTrue();
    }

    @Test
    void mutualRecursionThroughAMemberKeepsTheDependentButRaisesNoCycleOnTheType() {
        // Final review: a calls X and X calls a. impact(a) follows a -> X back to a (a cycle); the roll-up
        // never follows a link sourced in the origin set, so X is a row and the type carries no cycle.
        String x = "java.method:q.X#x()";
        GraphSnapshot graph = snapshot(declares(A), link(A, x, "calls"), link(x, A, "calls"));

        ImpactTraversalResult rolledUp = rolled(graph, List.of(A), 3, ROOMY);
        ImpactTraversalResult memberOrigin = traversal.findImpactedPolymorphic(graph, A, 3, ROOMY, Set.of(),
                false, SERVED_POLICY);

        assertThat(rows(rolledUp)).containsExactly(tuple(x, 1, "calls", Confidence.EXACT, A));
        assertThat(rolledUp.cycleDetected()).isFalse();
        assertThat(memberOrigin.cycleDetected()).isTrue();
    }

    @Test
    void reEnteringTheTypeThroughAnotherMemberIsNotACycleAndThatMemberStillWalks() {
        String c = "java.method:q.C#c()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(B, A, "calls"), link(c, B, "calls"));

        ImpactTraversalResult rolledUp = rolled(graph, List.of(A, B), 3, ROOMY);
        ImpactTraversalResult memberOrigin = traversal.findImpactedPolymorphic(graph, A, 3, ROOMY, Set.of(),
                false, SERVED_POLICY);

        assertThat(rows(rolledUp)).containsExactly(tuple(c, 1, "calls", Confidence.EXACT, B));
        assertThat(rolledUp.cycleDetected()).isFalse();
        // Feature 413: re-reaching T through b's declares edge is DAG reconvergence, not a cycle.
        assertThat(rows(memberOrigin)).containsExactly(
                tuple(T, 1, "declares", Confidence.EXACT, null),
                tuple(B, 1, "calls", Confidence.EXACT, null),
                tuple(c, 2, "calls", Confidence.EXACT, null));
        assertThat(memberOrigin.cycleDetected()).isFalse();
    }

    @Test
    void maxDepthBoundsTheDistanceFromTheMember() {
        String c = "java.method:q.C#c()";
        String d = "java.method:q.D#d()";
        GraphSnapshot graph = snapshot(declares(A), link(c, A, "calls"), link(d, c, "calls"));

        assertThat(rows(rolled(graph, List.of(A), 1, ROOMY))).containsExactly(
                tuple(c, 1, "calls", Confidence.EXACT, A));
        assertThat(rows(rolled(graph, List.of(A), 2, ROOMY))).containsExactly(
                tuple(c, 1, "calls", Confidence.EXACT, A),
                tuple(d, 2, "calls", Confidence.EXACT, A));
    }

    @Test
    void aLinkTypeScopeAppliesToEveryElementWalk() {
        String c = "java.method:q.C#c()";
        GraphSnapshot graph = snapshot(declares(A), link(S, T, "extends"), link(c, A, "calls"));

        ImpactTraversalResult extendsOnly = traversal.findImpactedRolledUp(graph, T, List.of(A), 1, ROOMY,
                Set.of("extends"), false, SERVED_POLICY);
        ImpactTraversalResult callsOnly = traversal.findImpactedRolledUp(graph, T, List.of(A), 1, ROOMY,
                Set.of("calls"), false, SERVED_POLICY);

        assertThat(rows(extendsOnly)).containsExactly(tuple(S, 1, "extends", Confidence.EXACT, null));
        assertThat(rows(callsOnly)).containsExactly(tuple(c, 1, "calls", Confidence.EXACT, A));
    }

    @Test
    void theCallsFacetPolicyAppliesToMemberWalks() {
        String c = "java.method:q.C#c()";
        String mentioner = "java.method:q.M#m()";
        GraphSnapshot graph = snapshot(declares(A), link(c, A, "calls"),
                link(mentioner, A, "calls", Map.of("invocationForm", "method-ref")));

        ImpactTraversalResult served = rolled(graph, List.of(A), 1, ROOMY);
        ImpactTraversalResult widened = traversal.findImpactedRolledUp(graph, T, List.of(A), 1, ROOMY, Set.of(),
                false, new CallsFacetPolicy(true, false));

        assertThat(rows(served)).containsExactly(tuple(c, 1, "calls", Confidence.EXACT, A));
        assertThat(rows(widened)).containsExactly(
                tuple(c, 1, "calls", Confidence.EXACT, A),
                tuple(mentioner, 1, "calls", Confidence.EXACT, A));
    }

    @ParameterizedTest(name = "budget {0}")
    @CsvSource({
            "0, 0, true, ''",
            "1, 1, true, ''",
            "2, 2, true, S",
            "3, 3, true, S",
            "4, 4, true, S Ca",
            "5, 5, true, S Ca",
            "6, 6, false, S Ca Cb"
    })
    void oneBudgetCoversTheOriginThenEachMemberInIdOrder(int budget, int visited, boolean exhausted,
            String expected) {
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(S, T, "extends"),
                link("java.method:p.Ca#use()", A, "calls"), link("java.method:p.Cb#use()", B, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A, B), 1, budget);

        assertThat(result.nodesVisited()).isEqualTo(visited);
        assertThat(result.budgetExhausted()).isEqualTo(exhausted);
        List<Tuple> rows = new ArrayList<>();
        for (String name : expected.isEmpty() ? new String[0] : expected.split(" ")) {
            rows.add(switch (name) {
                case "S" -> tuple(S, 1, "extends", Confidence.EXACT, null);
                case "Ca" -> tuple("java.method:p.Ca#use()", 1, "calls", Confidence.EXACT, A);
                default -> tuple("java.method:p.Cb#use()", 1, "calls", Confidence.EXACT, B);
            });
        }
        assertThat(rows(result)).containsExactlyElementsOf(rows);
    }

    @Test
    void aSharedBudgetCanCutARollUpThatEachMemberWalkWouldFitAlone() {
        String ca = "java.method:p.Ca#use()";
        String cb = "java.method:p.Cb#use()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(ca, A, "calls"), link(cb, B, "calls"));

        ImpactTraversalResult rolledUp = rolled(graph, List.of(A, B), 1, 4);

        assertThat(rows(rolledUp)).containsExactly(tuple(ca, 1, "calls", Confidence.EXACT, A));
        assertThat(rolledUp.budgetExhausted()).isTrue();
        assertThat(rolledUp.nodesVisited()).isEqualTo(4);
        assertThat(traversal.findImpactedPolymorphic(graph, B, 1, 4, Set.of(), false, SERVED_POLICY)
                .budgetExhausted()).isFalse();
    }

    @Test
    void upwardSupersSpendNoBudgetSoALaterMembersDependentStillFits() {
        String c = "java.method:q.C#c()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(A, "java.method:p.S1#a()", "overrides"),
                link("java.method:p.S1#a()", "java.method:p.S2#a()", "overrides"), link(c, B, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A, B), 2, 4);

        // T, a, b, C: neither super is visited, so the budget of 4 is exactly enough.
        assertThat(rows(result)).containsExactly(tuple(c, 1, "calls", Confidence.EXACT, B));
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.nodesVisited()).isEqualTo(4);
    }

    /**
     * Spec gate round 3 (research D8): FR-003 keeps every dependent but can change a row's metadata.
     * Unfiltered, {@code b} visits {@code n} first as a terminal caller and the union misses {@code x}
     * (a base row: calls, EXACT). Filtered, {@code h} visits {@code n} as an overrider and the union
     * reaches {@code x} through it: overrides, INFERRED. The contract is the filtered walk.
     */
    @Test
    void theRollUpRowIsTheFilteredWalksRowEvenWhenTheRoleRaceChanges() {
        String h = "java.method:p.X#h()";
        String n = "java.method:q.N#n()";
        String u = "java.method:q.U#u()";
        String v = "java.method:q.V#v()";
        String x = "java.method:q.X#x()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(B, A, "overrides"), link(h, A, "overrides"),
                link(n, h, "overrides"), link(u, B, "overrides"), link(v, u, "overrides"), link(n, B, "calls"),
                link(x, n, "calls"), link(x, v, "calls"));

        ImpactTraversalResult result = rolled(graph, List.of(A, B), 3, ROOMY);
        ImpactTraversalResult memberA = traversal.findImpactedPolymorphic(graph, A, 3, ROOMY, Set.of(), false,
                SERVED_POLICY);

        assertThat(rows(result)).containsExactly(
                tuple(h, 1, "overrides", Confidence.EXACT, A),
                tuple(n, 1, "calls", Confidence.EXACT, B),
                tuple(u, 1, "overrides", Confidence.EXACT, B),
                tuple(v, 2, "overrides", Confidence.EXACT, B),
                tuple(x, 3, "overrides", Confidence.INFERRED, A));
        assertThat(rows(memberA)).filteredOn(row -> row.toArray()[0].equals(x))
                .containsExactly(tuple(x, 3, "calls", Confidence.EXACT, null));
    }

    @Test
    void anOriginWithNoMembersReturnsExactlyTheSingleOriginWalk() {
        GraphSnapshot graph = snapshot(link(S, T, "extends"), link("java.method:q.R#r()", T, "reads"));

        ImpactTraversalResult rolledUp = rolled(graph, List.of(), 2, ROOMY);

        assertThat(rolledUp).isEqualTo(traversal.findImpactedPolymorphic(graph, T, 2, ROOMY, Set.of(), false,
                SERVED_POLICY));
        assertThat(rows(rolledUp)).containsExactly(
                tuple(S, 1, "extends", Confidence.EXACT, null),
                tuple("java.method:q.R#r()", 1, "reads", Confidence.EXACT, null));
    }

    @Test
    void memberIdsAreDeduplicatedSortedAndNeverIncludeTheOrigin() {
        String d = "java.method:q.D#d()";
        GraphSnapshot graph = snapshot(declares(A), declares(B), link(d, A, "calls"), link(d, B, "calls"),
                link(S, T, "extends"));

        ImpactTraversalResult messy = rolled(graph, List.of(B, A, T, A), 1, ROOMY);

        assertThat(messy).isEqualTo(rolled(graph, List.of(A, B), 1, ROOMY));
        assertThat(rows(messy)).containsExactly(
                tuple(S, 1, "extends", Confidence.EXACT, null),
                tuple(d, 1, "calls", Confidence.EXACT, A));
    }

    private ImpactTraversalResult rolled(GraphSnapshot graph, List<String> members, int depth, int budget) {
        return traversal.findImpactedRolledUp(graph, T, members, depth, budget, Set.of(), false, SERVED_POLICY);
    }

    private static List<Tuple> rows(ImpactTraversalResult result) {
        return result.hops().stream()
                .map(h -> tuple(h.artifactId(), h.hopDistance(), h.linkType(), h.confidence(), h.viaMember()))
                .toList();
    }

    private static Link declares(String member) {
        return link(T, member, "declares");
    }

    static GraphSnapshot snapshot(Link... links) {
        List<Artifact> artifacts = Stream.of(links).flatMap(link -> Stream.of(link.sourceId(), link.targetId()))
                .distinct()
                .map(id -> new Artifact(id, id.substring(0, id.indexOf(':')), "fixture", id, id, "Fixture " + id,
                        "", "src/Fixture.java", Map.of(), "fixture", "g", evidence()))
                .toList();
        return new GraphSnapshotStore().build("g", "g", artifacts, List.of(links));
    }

    static Link link(String source, String target, String type) {
        return link(source, target, type, Map.of());
    }

    static Link link(String source, String target, String type, Map<String, Object> fields) {
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                "fixture", fields, "fixture", "g", evidence());
    }

    private static List<Evidence> evidence() {
        return List.of(new Evidence("fixture", "src/Fixture.java", 1, 1, "", "graph fixture",
                Confidence.EXACT));
    }
}
