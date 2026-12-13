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
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GraphTraversalServicePathEdgeTest {
    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    void findPathReturnsShortestPathBeforeLongerAlternative() {
        Link slowA = link("a:start", "a:middle", "calls", "slow-a");
        Link slowB = link("a:middle", "a:end", "calls", "slow-b");
        Link direct = link("a:start", "a:end", "calls", "direct");
        GraphSnapshot snapshot = snapshot(List.of(slowA, slowB, direct));

        GraphPath path = traversal.findPath(snapshot, "a:start", "a:end", 3).orElseThrow();

        assertThat(path.artifactIds()).containsExactly("a:start", "a:end");
        assertThat(path.edges()).containsExactly(direct);
        assertThat(path.edges().getFirst().reason()).isEqualTo("direct");
    }

    @Test
    void findPathReturnsDeterministicShortestPathUnderGlobalPruning() {
        // Feature 123: 'a:shared' is reachable at equal depth via 'a:left' (enqueued first) and 'a:right'.
        // The global visited set claims it via 'a:left', so the 'a:right->a:shared' sibling is suppressed.
        // The returned path is byte-identical to the prior per-path code (tie-break preserved), AND the
        // suppression is proven by nodesVisited excluding a second arrival at 'a:shared'.
        Link branchA = link("a:start", "a:left", "calls", "left");
        Link branchB = link("a:start", "a:right", "calls", "right");
        Link deadEnd = link("a:left", "a:shared", "calls", "dead-end");
        Link shared = link("a:right", "a:shared", "calls", "shared");
        Link target = link("a:shared", "a:end", "calls", "target");
        GraphSnapshot snapshot = snapshot(List.of(branchA, branchB, deadEnd, shared, target));

        PathSearchResult result = traversal.findPathWithin(snapshot, "a:start", "a:end", 3,
                GraphTraversalService.DEFAULT_MAX_VISITED_NODES);
        GraphPath path = result.path().orElseThrow();

        assertThat(path.artifactIds()).containsExactly("a:start", "a:left", "a:shared", "a:end");
        assertThat(path.edges()).containsExactly(branchA, deadEnd, target);
        // Pruning proof: only a:start, a:left, a:right, a:shared enter visited (a:end is the returned
        // target, never added; a:shared is NOT counted twice). The suppressed 'shared' edge is absent above.
        assertThat(result.nodesVisited()).isEqualTo(4);
        assertThat(path.edges()).doesNotContain(shared);
        // The 4-arg delegate still returns the identical path for existing callers.
        assertThat(traversal.findPath(snapshot, "a:start", "a:end", 3).orElseThrow().artifactIds())
                .containsExactly("a:start", "a:left", "a:shared", "a:end");
    }

    @Test
    void findPathRejectsNullAndNegativeDepthInputsAsEmptyResults() {
        GraphSnapshot snapshot = snapshot(List.of(link("a:start", "a:end", "calls", "direct")));

        assertThat(traversal.findPath(null, "a:start", "a:end", 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, null, "a:end", 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, "a:start", null, 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, "a:start", "a:end", -1)).isEmpty();
    }

    @Test
    void forwardPathsAndReversePathsRejectBlankIdsAsEmptyResults() {
        // Same defense-in-depth as findPath: blank IDs at the lowest layer
        // produce empty results rather than running the BFS to exhaustion.
        GraphSnapshot snapshot = snapshot(List.of(link("a:start", "a:end", "calls", "direct")));

        assertThat(traversal.forwardPaths(snapshot, "", "a:end", 1)).isEmpty();
        assertThat(traversal.forwardPaths(snapshot, "a:start", "  ", 1)).isEmpty();
        assertThat(traversal.reversePaths(snapshot, "", "a:end", 1)).isEmpty();
        assertThat(traversal.reversePaths(snapshot, "a:start", "\t", 1)).isEmpty();
    }

    @Test
    void findPathRejectsBlankAndWhitespaceIdsAsEmptyResults() {
        // Regression guard for bug F: empty-string IDs used to trigger the
        // startId.equals(targetId) self-loop branch which returned a single-node
        // GraphPath with an empty artifactId — the upstream tracePath service then
        // emitted a TraceHop with all-empty fields. Defense-in-depth: findPath
        // rejects blank IDs at the lowest layer.
        GraphSnapshot snapshot = snapshot(List.of(link("a:start", "a:end", "calls", "direct")));

        assertThat(traversal.findPath(snapshot, "", "a:end", 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, "a:start", "", 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, "", "", 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, "  ", "a:end", 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, "a:start", "\t\n", 1)).isEmpty();
    }

    @Test
    void graphPathRequiresEdgesToMatchArtifactCount() {
        Link link = link("a:start", "a:end", "calls", "direct");

        assertThatThrownBy(() -> new GraphPath(List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("artifactIds is required");
        assertThatThrownBy(() -> new GraphPath(List.of("a:start", "a:end"), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("edges must connect adjacent artifactIds");
        assertThat(new GraphPath(List.of("a:start", "a:end"), List.of(link)).edges()).containsExactly(link);
    }

    private GraphSnapshot snapshot(List<Link> links) {
        // 055 migration: Builder requires all link endpoint IDs to be present as
        // artifacts. Collect unique IDs from the link list and add them.
        Set<String> seen = new LinkedHashSet<>();
        for (Link l : links) {
            seen.add(l.sourceId());
            seen.add(l.targetId());
        }
        List<Artifact> artifacts = seen.stream()
                .map(MigrationFixtures::artifact)
                .toList();
        return new GraphSnapshotStore().build("generation-007", "generation-007", artifacts, links);
    }

    private Link link(String source, String target, String type, String reason) {
        Evidence evidence = new Evidence("graph-edge-test", "src/Graph.java", 1, 1, reason,
                "fixture", Confidence.EXACT);
        return new Link(source + "|" + type + "|" + target + "|" + reason, source, target, type,
                Confidence.EXACT, reason, Map.of(), "graph-edge-test", "generation-007", List.of(evidence));
    }
}
