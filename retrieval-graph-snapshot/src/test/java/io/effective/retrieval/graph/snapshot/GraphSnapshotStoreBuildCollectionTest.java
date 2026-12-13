package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T021 (FR-009).
 *
 * <p>Verifies that {@link GraphSnapshotStore#build} accepts any
 * {@link Collection} (not just {@link List}) for artifacts and links, so
 * callers can pass a {@code LinkedHashSet}, a {@code Stream::toList}
 * result, or any other collection without first wrapping in an
 * {@link ArrayList}.
 *
 * <p>Feature 055 migration (T022): {@code snapshot.links()} →
 * {@code snapshot.linksUnboundedScan()}; Map-shaped adjacency assertions
 * ({@code snapshot.forwardAdjacency()}, {@code snapshot.reverseAdjacency()})
 * replaced with {@code snapshot.neighborsOut(id)} /
 * {@code snapshot.neighborsIn(id)} iterable assertions.
 */
class GraphSnapshotStoreBuildCollectionTest {

    @Test
    void buildAcceptsLinkedHashSetForArtifactsAndLinks() {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        Link ab = MigrationFixtures.link("java.class:A", "java.class:B", "calls");

        // LinkedHashSet preserves insertion order but is not a List.
        Collection<Artifact> artifactSet = new LinkedHashSet<>(List.of(a, b));
        Collection<Link> linkSet = new LinkedHashSet<>(List.of(ab));

        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", artifactSet, linkSet);

        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .containsExactly("java.class:A", "java.class:B");
        assertThat(snapshot.linkCount()).isEqualTo(1);
        assertThat(snapshot.neighborsOut("java.class:A")).containsExactly("java.class:B");
    }

    @Test
    void buildOutputValueEqualForCollectionVsList() {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        Link ab = MigrationFixtures.link("java.class:A", "java.class:B", "calls");

        GraphSnapshot fromList = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(a, b), List.of(ab));
        GraphSnapshot fromSet = new GraphSnapshotStore().build("gen-1", "gen-1",
                new LinkedHashSet<>(List.of(a, b)), new LinkedHashSet<>(List.of(ab)));

        // Artifact IDs match
        List<String> fromListIds = StreamSupport.stream(fromList.artifacts().spliterator(), false)
                .map(Artifact::id).toList();
        List<String> fromSetIds = StreamSupport.stream(fromSet.artifacts().spliterator(), false)
                .map(Artifact::id).toList();
        assertThat(fromSetIds).isEqualTo(fromListIds);

        // Link counts match
        assertThat(fromSet.linkCount()).isEqualTo(fromList.linkCount());

        // Adjacency agrees
        assertThat(fromSet.neighborsOut("java.class:A"))
                .containsExactlyElementsOf(
                        StreamSupport.stream(fromList.neighborsOut("java.class:A").spliterator(), false)
                                .toList());
        assertThat(fromSet.neighborsIn("java.class:B"))
                .containsExactlyElementsOf(
                        StreamSupport.stream(fromList.neighborsIn("java.class:B").spliterator(), false)
                                .toList());
    }

    @Test
    void buildHandlesEmptyCollectionsWithoutNpe() {
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1",
                new LinkedHashSet<>(), new LinkedHashSet<>());

        assertThat(snapshot.artifacts()).isEmpty();
        assertThat(snapshot.linkCount()).isEqualTo(0);
        assertThat(snapshot.neighborsOut("any")).isEmpty();
        assertThat(snapshot.neighborsIn("any")).isEmpty();
    }
}
