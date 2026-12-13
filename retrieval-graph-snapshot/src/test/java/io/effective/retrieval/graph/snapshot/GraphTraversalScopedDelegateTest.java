package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 280 (T003/T004, research R3): the thin PUBLIC scoped overload
 * {@code findImpacted(snapshot, originId, maxDepth, allowedLinkTypes)} returns ONLY reverse
 * neighbours whose incoming edge type ∈ allowedLinkTypes, at depth 1. Additive: it delegates to
 * the existing private scoped walk; the 3-arg method is unchanged.
 */
class GraphTraversalScopedDelegateTest {
    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    void scopedDelegateReturnsOnlyAllowedReverseNeighboursAtDepthOne() {
        // origin = java.class:C. Reverse callers/dependents reach C via mixed edge types.
        GraphSnapshot snapshot = snapshot(List.of(
                link("java.class:Caller", "java.class:C", "calls", Confidence.EXACT),
                link("java.class:Injector", "java.class:C", "injects", Confidence.INFERRED),
                link("java.class:Reader", "java.class:C", "reads", Confidence.HEURISTIC),
                link("java.class:Writer", "java.class:C", "writes", Confidence.HEURISTIC),
                link("java.class:Tester", "java.class:C", "tests", Confidence.EXACT)));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, "java.class:C", 1,
                Set.of("calls", "injects", "tests"));

        // Only the calls/injects/tests reverse neighbours — NOT reads/writes.
        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Caller", "java.class:Injector", "java.class:Tester");
        assertThat(result.hops()).extracting(ImpactHop::linkType)
                .containsExactly("calls", "injects", "tests");
        assertThat(result.hops()).extracting(ImpactHop::hopDistance)
                .containsExactly(1, 1, 1);
    }

    @Test
    void scopedDelegateExcludesNeighboursReachedOnlyViaForbiddenEdge() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("java.class:Reader", "java.class:C", "reads", Confidence.HEURISTIC)));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, "java.class:C", 1, Set.of("calls"));

        assertThat(result.hops()).isEmpty();
    }

    @Test
    void scopedDelegateDoesNotAlterUnscopedThreeArgBehaviour() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("java.class:Caller", "java.class:C", "calls", Confidence.EXACT),
                link("java.class:Reader", "java.class:C", "reads", Confidence.HEURISTIC)));

        // The legacy 3-arg method still crosses ALL reverse edge types.
        ImpactTraversalResult unscoped = traversal.findImpacted(snapshot, "java.class:C", 1);

        assertThat(unscoped.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Caller", "java.class:Reader");
    }

    private GraphSnapshot snapshot(List<Link> links) {
        Set<String> seen = new LinkedHashSet<>();
        for (Link l : links) {
            seen.add(l.sourceId());
            seen.add(l.targetId());
        }
        List<Artifact> artifacts = seen.stream().map(MigrationFixtures::artifact).toList();
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }

    private Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("graph-test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "graph-test", "generation-1", List.of(evidence));
    }
}
