package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T009 (SC-006).
 *
 * <p>Edge-case matrix for adjacency invariants after streaming load.
 * Originally scoped for CSR-backed adjacency arrays; CSR was deferred to
 * Feature 055 (record's compact constructor uses {@code Map.copyOf}, which
 * destroys custom views). This test verifies the streaming loader produces
 * adjacency that matches the expected values across the enumerated edge cases.
 *
 * <p>Feature 055 migration (T022): Map-shaped adjacency assertions
 * ({@code snapshot.forwardAdjacency()}, {@code snapshot.reverseAdjacency()})
 * replaced with {@code snapshot.neighborsOut(id)} /
 * {@code snapshot.neighborsIn(id)} iterable assertions.
 * {@code snapshot.links()} replaced with {@code snapshot.linksUnboundedScan()}
 * and {@code snapshot.linkCount()}.
 */
class GraphSnapshotStoreCsrScratchInvariantTest {

    @TempDir
    Path tempDir;

    @Test
    void emptyGraphProducesEmptyAdjacency() throws Exception {
        GraphSnapshot snapshot = roundTrip(List.of(), List.of());

        assertThat(snapshot.artifacts()).isEmpty();
        assertThat(snapshot.linkCount()).isEqualTo(0);
        assertThat(snapshot.neighborsOut("any")).isEmpty();
        assertThat(snapshot.neighborsIn("any")).isEmpty();
    }

    @Test
    void singleNodeGraphHasNoAdjacencyEntries() throws Exception {
        GraphSnapshot snapshot = roundTrip(
                List.of(MigrationFixtures.artifact("java.class:Solo")),
                List.of());

        assertThat(snapshot.artifactCount()).isEqualTo(1);
        assertThat(snapshot.linkCount()).isEqualTo(0);
        assertThat(snapshot.neighborsOut("java.class:Solo")).isEmpty();
        assertThat(snapshot.neighborsIn("java.class:Solo")).isEmpty();
    }

    @Test
    void selfLoopAppearsInBothAdjacencyMaps() throws Exception {
        GraphSnapshot snapshot = roundTrip(
                List.of(MigrationFixtures.artifact("java.class:Self")),
                List.of(MigrationFixtures.link("java.class:Self", "java.class:Self", "calls")));

        assertThat(snapshot.linkCount()).isEqualTo(1);
        assertThat(snapshot.neighborsOut("java.class:Self")).containsExactly("java.class:Self");
        assertThat(snapshot.neighborsIn("java.class:Self")).containsExactly("java.class:Self");
    }

    @Test
    void parallelEdgesAreDeduplicatedByLinkMerge() throws Exception {
        GraphSnapshot snapshot = roundTrip(
                List.of(MigrationFixtures.artifact("java.class:A"),
                        MigrationFixtures.artifact("java.class:B")),
                List.of(MigrationFixtures.link("java.class:A", "java.class:B", "calls"),
                        MigrationFixtures.link("java.class:A", "java.class:B", "calls")));

        // Link.merge collapses the two parallel edges into one
        assertThat(snapshot.linkCount()).isEqualTo(1);
        assertThat(snapshot.neighborsOut("java.class:A")).containsExactly("java.class:B");
    }

    @Test
    void zeroDegreeNodeHasNoReverseEntry() throws Exception {
        // A is a source but has no incoming edges
        GraphSnapshot snapshot = roundTrip(
                List.of(MigrationFixtures.artifact("java.class:A"),
                        MigrationFixtures.artifact("java.class:B")),
                List.of(MigrationFixtures.link("java.class:A", "java.class:B", "calls")));

        assertThat(snapshot.neighborsOut("java.class:A")).containsExactly("java.class:B");
        // B has no out-neighbors
        assertThat(snapshot.neighborsOut("java.class:B")).isEmpty();
        // A has no in-neighbors
        assertThat(snapshot.neighborsIn("java.class:A")).isEmpty();
        assertThat(snapshot.neighborsIn("java.class:B")).containsExactly("java.class:A");
    }

    @Test
    void baselineFiveNodeSevenEdgeGraphMatchesBuildOutput() throws Exception {
        // A baseline non-trivial fixture exercising the full streaming-load path
        var a = MigrationFixtures.artifact("java.class:A");
        var b = MigrationFixtures.artifact("java.class:B");
        var c = MigrationFixtures.artifact("java.class:C");
        var d = MigrationFixtures.artifact("java.class:D");
        var e = MigrationFixtures.artifact("java.class:E");
        List<io.effective.retrieval.core.api.model.Link> links = List.of(
                MigrationFixtures.link("java.class:A", "java.class:B", "calls"),
                MigrationFixtures.link("java.class:A", "java.class:C", "calls"),
                MigrationFixtures.link("java.class:B", "java.class:D", "calls"),
                MigrationFixtures.link("java.class:C", "java.class:D", "calls"),
                MigrationFixtures.link("java.class:D", "java.class:E", "calls"),
                MigrationFixtures.link("java.class:B", "java.class:E", "calls"),
                MigrationFixtures.link("java.class:E", "java.class:A", "calls"));

        GraphSnapshot snapshot = roundTrip(List.of(a, b, c, d, e), links);

        assertThat(snapshot.artifactCount()).isEqualTo(5);
        assertThat(snapshot.linkCount()).isEqualTo(7);
        assertThat(snapshot.neighborsOut("java.class:A"))
                .containsExactlyInAnyOrder("java.class:B", "java.class:C");
        assertThat(snapshot.neighborsOut("java.class:B"))
                .containsExactlyInAnyOrder("java.class:D", "java.class:E");
        assertThat(snapshot.neighborsIn("java.class:A"))
                .containsExactly("java.class:E");
        assertThat(snapshot.neighborsIn("java.class:D"))
                .containsExactlyInAnyOrder("java.class:B", "java.class:C");
    }

    private GraphSnapshot roundTrip(
            List<io.effective.retrieval.core.api.model.Artifact> artifacts,
            List<io.effective.retrieval.core.api.model.Link> links) throws Exception {
        GraphSnapshot original = new GraphSnapshotStore().build("gen-1", "gen-1", artifacts, links);
        Path file = tempDir.resolve("csr-edge-case-" + System.nanoTime() + ".json");
        new GraphSnapshotStore().save(file, original);
        return new GraphSnapshotStore().load(file);
    }
}
