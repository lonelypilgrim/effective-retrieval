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

class GraphTraversalServicePathTest {
    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    void findPathReturnsOrderedArtifactIdsAndConnectingLinks() {
        Link injects = link("spring.bean:orderService", "java.class:OrderServiceImpl", "injects");
        Link reads = link("java.class:OrderServiceImpl", "db.table:orders", "reads");
        GraphSnapshot snapshot = snapshot(List.of(injects, reads));

        GraphPath path = traversal.findPath(snapshot, "spring.bean:orderService", "db.table:orders", 3)
                .orElseThrow();

        assertThat(path.artifactIds()).containsExactly(
                "spring.bean:orderService",
                "java.class:OrderServiceImpl",
                "db.table:orders");
        assertThat(path.edges()).containsExactly(injects, reads);
    }

    @Test
    void findPathReturnsEmptyForDisconnectedArtifacts() {
        GraphSnapshot snapshot = snapshot(List.of(
                link("spring.bean:orderService", "java.class:OrderServiceImpl", "injects"),
                link("java.class:InvoiceService", "db.table:invoices", "reads")));

        assertThat(traversal.findPath(snapshot, "spring.bean:orderService", "db.table:orders", 3)).isEmpty();
    }

    @Test
    void findPathAvoidsCyclesAndStillFindsTarget() {
        Link first = link("a:one", "a:two", "calls");
        Link cycle = link("a:two", "a:one", "calls");
        Link target = link("a:two", "a:three", "calls");
        GraphSnapshot snapshot = snapshot(List.of(first, cycle, target));

        GraphPath path = traversal.findPath(snapshot, "a:one", "a:three", 3).orElseThrow();

        assertThat(path.artifactIds()).containsExactly("a:one", "a:two", "a:three");
        assertThat(path.edges()).containsExactly(first, target);
    }

    @Test
    void findPathRespectsMaxDepthBoundaries() {
        Link first = link("a:one", "a:two", "calls");
        Link second = link("a:two", "a:three", "calls");
        GraphSnapshot snapshot = snapshot(List.of(first, second));

        assertThat(traversal.findPath(snapshot, "a:one", "a:one", 0).orElseThrow().artifactIds())
                .containsExactly("a:one");
        assertThat(traversal.findPath(snapshot, "a:one", "a:three", 1)).isEmpty();
        assertThat(traversal.findPath(snapshot, "a:one", "a:three", 2).orElseThrow().artifactIds())
                .containsExactly("a:one", "a:two", "a:three");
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

    private Link link(String source, String target, String type) {
        Evidence evidence = new Evidence("graph-test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", Confidence.EXACT);
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT, "fixture",
                Map.of(), "graph-test", "generation-007", List.of(evidence));
    }
}
