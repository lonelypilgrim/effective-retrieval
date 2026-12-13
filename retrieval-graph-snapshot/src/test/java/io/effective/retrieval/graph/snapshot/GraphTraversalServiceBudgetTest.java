package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 123: bounded {@code findPathWithin} — global visited set + deterministic node-visit budget.
 * Each test pins a distinct behaviour with exact assertions (path, edges, nodesVisited, exhaustion).
 * Node ids are {@code n:}-prefixed because the snapshot fixtures require kind-prefixed artifact ids.
 */
class GraphTraversalServiceBudgetTest {
    private final GraphTraversalService traversal = new GraphTraversalService();
    private static final int BIG = GraphTraversalService.DEFAULT_MAX_VISITED_NODES;

    // T002 — PathSearchResult invariants and mutual exclusion.
    @Test
    void pathSearchResultRejectsFoundAndExhaustedTogetherAndNegativeCounts() {
        GraphPath path = new GraphPath(List.of("n:a", "n:b"), List.of(link("n:a", "n:b")));
        assertThatThrownBy(() -> new PathSearchResult(Optional.of(path), true, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("budget-exhausted");
        assertThatThrownBy(() -> new PathSearchResult(Optional.empty(), false, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nodesVisited");
        assertThat(PathSearchResult.found(path, 2).budgetExhausted()).isFalse();
        assertThat(PathSearchResult.budgetExhausted(7).path()).isEmpty();
        assertThat(PathSearchResult.noPath(4).budgetExhausted()).isFalse();
    }

    // T003 — visited-set PRUNING PROOF: a high-fan-out diamond. An un-pruned BFS would enqueue shared via
    // every middle node; the global visited set claims it once, so nodesVisited == the exact node count and
    // the suppressed sibling edges are absent from the returned shortest path.
    @Test
    void findPathWithinClaimsSharedNodeOnceAcrossHighFanOut() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("n:start", "n:m1"), link("n:start", "n:m2"), link("n:start", "n:m3"),
                link("n:m1", "n:shared"), link("n:m2", "n:shared"), link("n:m3", "n:shared"),
                link("n:shared", "n:end")));

        PathSearchResult result = traversal.findPathWithin(snapshot, "n:start", "n:end", 5, BIG);

        // n:start, n:m1, n:m2, n:m3, n:shared all entered visited (target n:end is returned, never added) = 5.
        assertThat(result.nodesVisited()).isEqualTo(5);
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.path()).isPresent();
        assertThat(result.path().get().artifactIds()).containsExactly("n:start", "n:m1", "n:shared", "n:end");
        assertThat(result.path().get().edges()).extracting(Link::sourceId)
                .containsExactly("n:start", "n:m1", "n:shared");
    }

    // T004 — budget BOUNDARY: a 3-distinct-visit chain. budget == 3 finds; budget == 2 exhausts.
    @Test
    void budgetBoundaryFindsAtExactlyEnoughAndExhaustsOneBelow() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("n:start", "n:a"), link("n:a", "n:b"), link("n:b", "n:target")));

        PathSearchResult found = traversal.findPathWithin(snapshot, "n:start", "n:target", 5, 3);
        assertThat(found.path()).isPresent();
        assertThat(found.path().get().artifactIds()).containsExactly("n:start", "n:a", "n:b", "n:target");
        assertThat(found.nodesVisited()).isEqualTo(3);
        assertThat(found.budgetExhausted()).isFalse();

        PathSearchResult exhausted = traversal.findPathWithin(snapshot, "n:start", "n:target", 5, 2);
        assertThat(exhausted.path()).isEmpty();
        assertThat(exhausted.budgetExhausted()).isTrue();
        assertThat(exhausted.nodesVisited()).isEqualTo(2);
    }

    // T004 — degenerate budgets. 0 ⇒ cannot even mark start; 1 ⇒ only a direct edge is found (target return
    // precedes the budget check), a 2-hop pair exhausts.
    @Test
    void zeroAndOneNodeBudgetsBehaveAtTheBoundary() {
        GraphSnapshot direct = snapshot(List.of(link("n:start", "n:target")));
        GraphSnapshot twoHop = snapshot(List.of(link("n:start", "n:a"), link("n:a", "n:target")));

        PathSearchResult zero = traversal.findPathWithin(direct, "n:start", "n:target", 5, 0);
        assertThat(zero.budgetExhausted()).isTrue();
        assertThat(zero.nodesVisited()).isZero();

        PathSearchResult oneDirect = traversal.findPathWithin(direct, "n:start", "n:target", 5, 1);
        assertThat(oneDirect.path()).isPresent();
        assertThat(oneDirect.path().get().artifactIds()).containsExactly("n:start", "n:target");
        assertThat(oneDirect.nodesVisited()).isEqualTo(1);

        PathSearchResult oneTwoHop = traversal.findPathWithin(twoHop, "n:start", "n:target", 5, 1);
        assertThat(oneTwoHop.budgetExhausted()).isTrue();
        assertThat(oneTwoHop.nodesVisited()).isEqualTo(1);
    }

    // T005 — determinism: identical PathSearchResult (incl. nodesVisited) on repeat over the same snapshot.
    @Test
    void findPathWithinIsDeterministicAcrossRepeatedCalls() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("n:start", "n:m1"), link("n:start", "n:m2"),
                link("n:m1", "n:shared"), link("n:m2", "n:shared"), link("n:shared", "n:end")));

        PathSearchResult first = traversal.findPathWithin(snapshot, "n:start", "n:end", 5, BIG);
        PathSearchResult second = traversal.findPathWithin(snapshot, "n:start", "n:end", 5, BIG);

        assertThat(first).isEqualTo(second);
        assertThat(first.nodesVisited()).isEqualTo(second.nodesVisited());
    }

    // T005 — a cycle does not cause re-expansion or a hang; shortest path returned, nodesVisited bounded.
    @Test
    void findPathWithinTerminatesThroughACycle() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("n:start", "n:a"), link("n:a", "n:b"), link("n:b", "n:a"), link("n:a", "n:target")));

        PathSearchResult result = traversal.findPathWithin(snapshot, "n:start", "n:target", 5, BIG);

        assertThat(result.path()).isPresent();
        assertThat(result.path().get().artifactIds()).containsExactly("n:start", "n:a", "n:target");
        assertThat(result.budgetExhausted()).isFalse();
        // nodes: n:start, n:a, n:b (b enqueued before the a->target edge in insertion order); target returned.
        assertThat(result.nodesVisited()).isEqualTo(3);
    }

    // T005 — from == to returns the trivial path even at maxDepth 0 and budget 0 (resolves before budget).
    @Test
    void findPathWithinReturnsTrivialSelfPathRegardlessOfDepthOrBudget() {
        GraphSnapshot snapshot = snapshot(List.of(link("n:x", "n:y")));

        PathSearchResult result = traversal.findPathWithin(snapshot, "n:x", "n:x", 0, 0);

        assertThat(result.path()).isPresent();
        assertThat(result.path().get().artifactIds()).containsExactly("n:x");
        assertThat(result.path().get().edges()).isEmpty();
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.nodesVisited()).isEqualTo(1);
    }

    // T005 — from != to with maxDepth 0: no neighbours examined ⇒ no path, NOT budget-exhausted.
    @Test
    void findPathWithinReturnsNoPathNotExhaustedAtZeroDepth() {
        GraphSnapshot snapshot = snapshot(List.of(link("n:start", "n:target")));

        PathSearchResult result = traversal.findPathWithin(snapshot, "n:start", "n:target", 0, BIG);

        assertThat(result.path()).isEmpty();
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.nodesVisited()).isEqualTo(1);
    }

    // Disconnected components ⇒ no path, NOT budget-exhausted (the genuine no-path side of the distinction).
    @Test
    void findPathWithinReportsNoPathForDisconnectedComponents() {
        GraphSnapshot snapshot = snapshot(List.of(link("n:start", "n:a"), link("n:other", "n:target")));

        PathSearchResult result = traversal.findPathWithin(snapshot, "n:start", "n:target", 5, BIG);

        assertThat(result.path()).isEmpty();
        assertThat(result.budgetExhausted()).isFalse();
    }

    // The 4-arg findPath delegate preserves the Optional<GraphPath> API for existing callers/tests.
    @Test
    void fourArgFindPathDelegatesToBoundedSearch() {
        GraphSnapshot snapshot = snapshot(List.of(link("n:start", "n:target")));

        assertThat(traversal.findPath(snapshot, "n:start", "n:target", 5)).isPresent();
        assertThat(traversal.findPath(snapshot, "n:start", "n:missing", 5)).isEmpty();
    }

    private GraphSnapshot snapshot(List<Link> links) {
        Set<String> seen = new LinkedHashSet<>();
        for (Link l : links) {
            seen.add(l.sourceId());
            seen.add(l.targetId());
        }
        List<Artifact> artifacts = seen.stream().map(MigrationFixtures::artifact).toList();
        return new GraphSnapshotStore().build("generation-123", "generation-123", artifacts, links);
    }

    private Link link(String source, String target) {
        Evidence evidence = new Evidence("budget-test", "src/Graph.java", 1, 1, source + "->" + target,
                "fixture", Confidence.EXACT);
        return new Link(source + "|calls|" + target, source, target, "calls",
                Confidence.EXACT, source + "->" + target, Map.of(), "budget-test", "generation-123",
                List.of(evidence));
    }
}
