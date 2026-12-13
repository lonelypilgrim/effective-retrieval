package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 122 T057 [US4]: T-DET-SWAP (data-model §13, D6). Two colliding same-id entities with relpaths A &lt; B;
 * the {@code path}-scope conflict id is keyed at {@code min(A,B)} = A REGARDLESS of which artifact
 * arrives (and survives) first. First-arrival survivor identity is NOT order-stable, but
 * {@code min(relpath)} is — so the conflict decision id is identical in both orderings.
 */
class MinRelpathSwapDeterminismTest {

    private static final String CONFLICT_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:path:" + MixedSameIdFixtureExtraction.RELPATH_A;

    @TempDir
    Path rootAfirst;
    @TempDir
    Path rootBfirst;

    @Test
    void conflictIdIsMinRelpathWhicheverArrivesFirst() {
        List<Artifact> pair = MixedSameIdFixtureExtraction.sameIdEntityPair(); // [A=javax, B=jakarta]
        Artifact a = pair.get(0);
        Artifact b = pair.get(1);

        String idAfirst = conflictId(List.of(a, b), rootAfirst);
        String idBfirst = conflictId(List.of(b, a), rootBfirst);

        assertThat(idAfirst).isEqualTo(CONFLICT_ID);
        assertThat(idBfirst).isEqualTo(CONFLICT_ID);
        assertThat(idAfirst).isEqualTo(idBfirst);
    }

    private String conflictId(List<Artifact> ordered, Path root) {
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(MixedSameIdFixtureExtraction.conflictPlugin(new ArrayList<>(ordered)))).index(root);
        return manifest.frameworkSelections().keySet().stream()
                .filter(id -> id.contains(":path:"))
                .findFirst().orElseThrow();
    }
}
