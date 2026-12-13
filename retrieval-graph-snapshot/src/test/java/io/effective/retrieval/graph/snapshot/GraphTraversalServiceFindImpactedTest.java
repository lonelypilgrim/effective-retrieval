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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.assertj.core.api.Assertions.assertThat;

class GraphTraversalServiceFindImpactedTest {
    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    void givenLinearChainFindImpactedReturnsAllHopsWithCorrectDistances() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("artifact:A", "artifact:B", "calls"),
                link("artifact:B", "artifact:C", "calls"),
                link("artifact:C", "artifact:D", "calls")));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:D", 10);

        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("artifact:C", "artifact:B", "artifact:A");
        assertThat(result.hops()).extracting(ImpactHop::hopDistance)
                .containsExactly(1, 2, 3);
        assertThat(result.cycleDetected()).isFalse();
    }

    @Test
    void givenDirectDependentsFindImpactedReturnsDistanceOneInArtifactOrder() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("artifact:B", "artifact:C", "calls"),
                link("artifact:A", "artifact:C", "reads")));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:C", 5);

        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("artifact:A", "artifact:B");
        assertThat(result.hops()).extracting(ImpactHop::hopDistance)
                .containsExactly(1, 1);
    }

    @Test
    void givenNoReverseEdgesFindImpactedReturnsEmptyHops() {
        GraphSnapshot snapshot = snapshot(List.of(link("artifact:A", "artifact:B", "calls")));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:A", 5);

        assertThat(result.hops()).isEmpty();
        assertThat(result.cycleDetected()).isFalse();
    }

    @Test
    void givenUnknownOriginFindImpactedReturnsEmptyHops() {
        ImpactTraversalResult result = traversal.findImpacted(snapshot(List.of()), "artifact:missing", 5);

        assertThat(result.hops()).isEmpty();
        assertThat(result.cycleDetected()).isFalse();
    }

    @Test
    void givenMaxDepthZeroFindImpactedReturnsEmptyHops() {
        GraphSnapshot snapshot = snapshot(List.of(link("artifact:A", "artifact:B", "calls")));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:B", 0);

        assertThat(result.hops()).isEmpty();
        assertThat(result.cycleDetected()).isFalse();
    }

    @Test
    void givenMaxDepthOneFindImpactedReturnsOnlyDirectDependents() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("artifact:A", "artifact:B", "calls"),
                link("artifact:B", "artifact:C", "calls"),
                link("artifact:C", "artifact:D", "calls")));

        ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:D", 1);

        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("artifact:C");
        assertThat(result.hops()).extracting(ImpactHop::hopDistance)
                .containsExactly(1);
    }

    @Nested
    class LinkTypeEvidence {
        @Test
        void givenLinkWithTypeFindImpactedPopulatesLinkTypeOnHop() {
            GraphSnapshot snapshot = snapshot(List.of(link("artifact:A", "artifact:B", "reads",
                    Confidence.INFERRED)));

            ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:B", 5);

            assertThat(result.hops()).extracting(ImpactHop::artifactId)
                    .containsExactly("artifact:A");
            assertThat(result.hops()).extracting(ImpactHop::linkType)
                    .containsExactly("reads");
            assertThat(result.hops()).extracting(ImpactHop::confidence)
                    .containsExactly(Confidence.INFERRED);
        }

        @Test
        void givenLinkWithTypeFindImpactedReturnsCorrectLinkTypeAndConfidence() {
            // Post-055: adjacency and links are always consistent (Builder rebuilds
            // adjacency from links). The old test
            // "givenNoMatchingLinkFindImpactedUsesUnknownLinkType" relied on a
            // snapshot where adjacency and links deliberately disagreed — that is
            // impossible to construct via the 055 interface. The "unknown"/HEURISTIC
            // fallback path in impactLink() can never be triggered post-055.
            // Replaced with a test that asserts the observable contract when a
            // typed link IS present.
            GraphSnapshot snapshot = snapshot(List.of(
                    link("artifact:A", "artifact:B", "writes", Confidence.INFERRED)));

            ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:B", 5);

            assertThat(result.hops()).extracting(ImpactHop::artifactId)
                    .containsExactly("artifact:A");
            assertThat(result.hops()).extracting(ImpactHop::linkType)
                    .containsExactly("writes");
            assertThat(result.hops()).extracting(ImpactHop::confidence)
                    .containsExactly(Confidence.INFERRED);
        }
    }

    @Nested
    class CycleDetection {
        @Test
        @Timeout(5)
        void givenTwoNodeCycleFindImpactedDoesNotLoopAndSetsCycleDetectedFlag() {
            GraphSnapshot snapshot = snapshot(List.of(
                    link("artifact:A", "artifact:B", "calls"),
                    link("artifact:B", "artifact:A", "calls")));

            ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:A", 10);

            assertThat(result.hops()).extracting(ImpactHop::artifactId)
                    .containsExactly("artifact:B");
            assertThat(result.cycleDetected()).isTrue();
        }

        @Test
        void givenThreeNodeCycleFindImpactedVisitsEachNodeOnce() {
            GraphSnapshot snapshot = snapshot(List.of(
                    link("artifact:A", "artifact:B", "calls"),
                    link("artifact:B", "artifact:C", "calls"),
                    link("artifact:C", "artifact:A", "calls")));

            ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:A", 10);

            assertThat(result.hops()).extracting(ImpactHop::artifactId)
                    .containsExactly("artifact:C", "artifact:B");
            assertThat(result.hops()).extracting(ImpactHop::hopDistance)
                    .containsExactly(1, 2);
            assertThat(result.cycleDetected()).isTrue();
        }

        @Test
        void givenNoCycleFindImpactedCycleDetectedFalse() {
            GraphSnapshot snapshot = snapshot(List.of(
                    link("artifact:A", "artifact:B", "calls"),
                    link("artifact:B", "artifact:C", "calls")));

            ImpactTraversalResult result = traversal.findImpacted(snapshot, "artifact:C", 10);

            assertThat(result.hops()).extracting(ImpactHop::artifactId)
                    .containsExactly("artifact:B", "artifact:A");
            assertThat(result.cycleDetected()).isFalse();
        }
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
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }

    private Link link(String source, String target, String type) {
        return link(source, target, type, Confidence.EXACT);
    }

    private Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("graph-test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "graph-test", "generation-1", List.of(evidence));
    }
}
