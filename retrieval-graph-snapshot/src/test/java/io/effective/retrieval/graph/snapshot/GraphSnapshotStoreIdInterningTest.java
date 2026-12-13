package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T007 (FR-002, FR-003).
 *
 * <p>Verifies that the streaming loader produces a {@link GraphSnapshot}
 * whose {@code String} IDs are reference-equal ({@code ==}) for identical
 * logical IDs across {@code artifacts}, {@code links}, and adjacency. The
 * canonical-ID intern table threaded through the streaming parser guarantees
 * that artifact IDs, link endpoint IDs, and CSR adjacency neighbor IDs all
 * resolve to the same interned instance.
 *
 * <p>Feature 055 migration (T022): {@code snapshot.forwardAdjacency()} /
 * {@code snapshot.reverseAdjacency()} replaced with
 * {@code snapshot.neighborsOut(id)} / {@code snapshot.neighborsIn(id)}.
 * {@code snapshot.links().get(0)} replaced with first element from
 * {@code snapshot.linksUnboundedScan()}.
 */
class GraphSnapshotStoreIdInterningTest {

    @TempDir
    Path tempDir;

    @Test
    void identicalIdsAcrossAllPositionsAreReferenceEqual() throws Exception {
        // Build a snapshot with two artifacts A and B, plus a link A -> B and
        // adjacency entries that reference both. Then save + reload via the
        // streaming loader and assert that every String "java.class:A" and
        // "java.class:B" returned by the loaded snapshot is the SAME Java
        // object regardless of which accessor exposed it.
        var artifactA = MigrationFixtures.artifact("java.class:A");
        var artifactB = MigrationFixtures.artifact("java.class:B");
        var linkAB = MigrationFixtures.link("java.class:A", "java.class:B", "calls");
        GraphSnapshot original = new GraphSnapshotStore().build(
                "gen-1", "gen-1", List.of(artifactA, artifactB), List.of(linkAB));

        Path file = tempDir.resolve("intern.json");
        new GraphSnapshotStore().save(file, original);

        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        // Capture the canonical String reference from artifact A
        String aFromArtifacts = null;
        String bFromArtifacts = null;
        for (var a : loaded.artifacts()) {
            if (a.id().equals("java.class:A")) {
                aFromArtifacts = a.id();
            } else if (a.id().equals("java.class:B")) {
                bFromArtifacts = a.id();
            }
        }
        assertThat(aFromArtifacts).isNotNull();
        assertThat(bFromArtifacts).isNotNull();

        // Link's source and target must be SAME instance as artifact ids
        Link loadedLink = loaded.linksUnboundedScan().iterator().next();
        assertThat(loadedLink.sourceId()).isSameAs(aFromArtifacts);
        assertThat(loadedLink.targetId()).isSameAs(bFromArtifacts);

        // neighborsOut key (for source A) neighbor string must be SAME instance as bFromArtifacts
        String bFromOut = null;
        for (String neighbor : loaded.neighborsOut("java.class:A")) {
            bFromOut = neighbor;
        }
        assertThat(bFromOut).isSameAs(bFromArtifacts);

        // neighborsIn key (for target B) neighbor string must be SAME instance as aFromArtifacts
        String aFromIn = null;
        for (String neighbor : loaded.neighborsIn("java.class:B")) {
            aFromIn = neighbor;
        }
        assertThat(aFromIn).isSameAs(aFromArtifacts);
    }
}
