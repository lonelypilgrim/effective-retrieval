package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMay;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMust;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.methodRefMust;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343, SC-011 — the filter runs AT THE EDGE, before enqueue and before every bound.
 *
 * <p>Placement is not a style question. If the predicate ran after enqueue, a dropped hop would still have
 * consumed a level of {@code maxDepth} and a slot of the union's node-visit budget, so the two defaults
 * would quietly SHRINK the reachable set beyond the hops they name — and a golden built at a generous depth
 * would never notice.
 *
 * <p>Each case below is built so that the two implementations give DIFFERENT answers: a further node is
 * reachable only if the dropped hop cost nothing.
 *
 * <p>The {@code impact.search_budget_exhausted} diagnostic is raised in {@code ImpactReadModel}, in another
 * module; asserting it from here would be dishonest. The budget-OCCUPANCY half lives here (the union's own
 * {@code budgetExhausted} flag and {@code nodesVisited} count); the diagnostic half is asserted on the
 * impact golden in {@code retrieval-core-runtime}.
 */
class CallsFacetOrderingTest {

    private static final String SUBJECT = "m:Subject#run";

    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    @DisplayName("a dropped hop consumes NO depth: the node behind it is still reachable at the same cap")
    void droppedHopConsumesNoDepth() {
        // Chain: Deep -> Mid -> Subject, where Mid->Subject is a `may` edge and would be dropped, plus a
        // parallel Kept -> Subject `must` edge and Deep -> Kept.
        //
        //   Deep --must--> Kept --must--> Subject
        //   Deep --must--> Mid  --may---> Subject
        //
        // At maxDepth = 2 the default walk must still reach Deep THROUGH Kept. If the filter ran after
        // enqueue, Mid would occupy the depth-1 frontier, Deep would be marked visited from Mid at depth 2,
        // and the assertion below would still pass — so the discriminating case is the SINGLE-path one
        // exercised by droppedHopDoesNotBlockAFurtherNode() below.
        GraphSnapshot snapshot = snapshot(List.of(
                directMust("m:Kept", SUBJECT),
                directMay("m:Mid", SUBJECT),
                directMust("m:Deep", "m:Kept"),
                directMust("m:Deep", "m:Mid")));

        List<String> defaultWalk = ids(traversal.findImpacted(snapshot, SUBJECT, 2, null,
                CallsFacetPolicy.defaults()).hops());

        assertThat(defaultWalk).contains("m:Kept", "m:Deep").doesNotContain("m:Mid");
        // Anti-vacuity at IDENTICAL bounds: widened, Mid is present.
        assertThat(ids(traversal.findImpacted(snapshot, SUBJECT, 2, null,
                new CallsFacetPolicy(true, true)).hops()))
                .contains("m:Kept", "m:Deep", "m:Mid");
    }

    @Test
    @DisplayName("a dropped hop does not mark its source visited, so a parallel `must` edge still reaches it")
    void droppedHopDoesNotBlockAFurtherNode() {
        // The visited-set case. `Shared` is reachable by BOTH a dropped `may` edge from Subject AND a kept
        // `must` edge from Kept, one hop further out:
        //
        //   Shared --may---> Subject      (dropped)
        //   Kept   --must--> Subject      (kept)
        //   Shared --must--> Kept         (kept)
        //
        // If the filter ran AFTER `visited.add(sourceId)`, Shared would already be marked from the seed
        // ring and the depth-2 arrival through Kept would be discarded as a cycle — Shared would vanish
        // from the blast radius entirely even though a fully-`must` path to it exists. It must not.
        GraphSnapshot snapshot = snapshot(List.of(
                directMay("m:Shared", SUBJECT),
                directMust("m:Kept", SUBJECT),
                directMust("m:Shared", "m:Kept")));

        List<String> defaultWalk = ids(traversal.findImpacted(snapshot, SUBJECT, 2, null,
                CallsFacetPolicy.defaults()).hops());

        assertThat(defaultWalk)
                .as("Shared is reachable by an all-`must` path and must survive the dropped parallel edge")
                .contains("m:Kept", "m:Shared");
        assertThat(hop(traversal.findImpacted(snapshot, SUBJECT, 2, null, CallsFacetPolicy.defaults())
                .hops(), "m:Shared").hopDistance())
                .as("and it arrives at distance 2 through Kept, not at distance 1 through the dropped edge")
                .isEqualTo(2);
    }

    @Test
    @DisplayName("a dropped hop consumes NO union node-visit budget")
    void droppedHopConsumesNoUnionBudget() {
        // Three callers, one of them `may`. With a budget of exactly 3 (M + 2 nodes) the default walk must
        // admit BOTH surviving callers and report budgetExhausted = false. If the filter ran after
        // visited.put, the dropped `may` caller would have eaten one of the two slots and one legitimate
        // caller would have been reported as budget-truncated — telling an agent the index is short when
        // the caller merely asked a narrower question.
        GraphSnapshot snapshot = snapshot(List.of(
                CallsFacetFixtures.calls("m:A", SUBJECT, "direct", "may"),
                directMust("m:B", SUBJECT),
                directMust("m:C", SUBJECT)));

        PolymorphicCallerUnion.UnionResult defaulted = new PolymorphicCallerUnion().compute(snapshot,
                SUBJECT, PolymorphicCallerUnion.Mode.CALLER_ENUMERATION, 3, 3, Set.of(),
                CallsFacetPolicy.defaults());

        assertThat(defaulted.members()).extracting(PolymorphicCallerUnion.Member::artifactId)
                .containsExactly("m:B", "m:C");
        assertThat(defaulted.budgetExhausted())
                .as("a caller-chosen scope is not an exhausted budget")
                .isFalse();
        assertThat(defaulted.nodesVisited())
                .as("M plus the two surviving callers — the dropped hop was never counted")
                .isEqualTo(3);

        // The same fixture, same budget, widened: NOW the budget really is exhausted. This is what proves
        // the flag is live rather than hard-wired false.
        PolymorphicCallerUnion.UnionResult widened = new PolymorphicCallerUnion().compute(snapshot, SUBJECT,
                PolymorphicCallerUnion.Mode.CALLER_ENUMERATION, 3, 3, Set.of(),
                new CallsFacetPolicy(true, true));
        assertThat(widened.budgetExhausted())
                .as("three callers do not fit a three-node budget, so the honest flag fires here")
                .isTrue();
    }

    @Test
    @DisplayName("the scoped walk has no node budget at all, so only the union can ever report exhaustion")
    void scopedWalkHasNoNodeBudget() {
        // Recorded because it is the reason a default filter must never be reported as a budget problem:
        // the base reverse walk is depth-bounded only. Any budgetExhausted an impact result carries comes
        // from the union, never from a facet drop.
        GraphSnapshot snapshot = snapshot(List.of(
                directMay("m:A", SUBJECT), methodRefMust("m:B", SUBJECT), directMust("m:C", SUBJECT)));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, SUBJECT, 3, null,
                CallsFacetPolicy.defaults());

        assertThat(ids(result.hops())).containsExactly("m:C");
        assertThat(result.budgetExhausted()).isFalse();
    }

    private static ImpactHop hop(List<ImpactHop> hops, String id) {
        return hops.stream().filter(h -> h.artifactId().equals(id)).findFirst().orElseThrow(
                () -> new AssertionError("no hop " + id + " in " + ids(hops)));
    }

    private static List<String> ids(List<ImpactHop> hops) {
        return hops.stream().map(ImpactHop::artifactId).toList();
    }
}
