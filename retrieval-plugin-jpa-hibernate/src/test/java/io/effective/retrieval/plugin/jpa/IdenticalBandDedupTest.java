package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 122 T050 [US2]: two same-id entities with IDENTICAL bands dedup normally — NO
 * {@code framework_version_conflict} (COUNT==0), the surviving band is unchanged, and the duplicate is
 * merged (US2 AS-3). Drives the REAL {@link IndexingCoordinator} two-phase dedup over a real-extracted,
 * real-stamped same-id jakarta pair.
 */
class IdenticalBandDedupTest {

    private static final String ENTITY_ID = "jpa.entity:com.acme.Patient";
    private static final String CONFLICT_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:path:" + MixedSameIdFixtureExtraction.RELPATH_A;

    @TempDir
    Path projectRoot;

    @Test
    void identicalBandsDedupWithoutConflict() {
        List<Artifact> pair = MixedSameIdFixtureExtraction.identicalBandEntityPair();
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(MixedSameIdFixtureExtraction.conflictPlugin(pair))).index(projectRoot);

        // No conflict diagnostic at all.
        assertThat(manifest.diagnostics())
                .noneMatch(d -> JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT.equals(d.code()));
        // No path-scope conflict decision registered.
        assertThat(manifest.frameworkSelections()).doesNotContainKey(CONFLICT_ID);

        // Surviving artifact keeps the consistent band and merges the duplicate occurrence.
        Artifact survivor = survivor();
        assertThat(survivor.fields()).containsEntry("versionBand", "jpa-jakarta");
        assertThat(survivor.fields().get("duplicateOccurrenceCount")).hasToString("2");
    }

    private Artifact survivor() {
        List<Artifact> artifacts = new java.util.ArrayList<>();
        new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts()
                .forEach(artifacts::add);
        return artifacts.stream().filter(a -> ENTITY_ID.equals(a.id())).findFirst().orElseThrow();
    }
}
