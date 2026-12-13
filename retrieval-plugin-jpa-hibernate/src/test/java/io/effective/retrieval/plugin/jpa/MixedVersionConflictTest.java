package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 122 T049 [US2]: cross-id conflict over the {@code mixed-same-id/} fixture — {@code com.acme.Patient}
 * declared {@code javax} under {@code moduleA/} and {@code jakarta} under {@code moduleB/} (one
 * {@code jpa.entity:com.acme.Patient} id, differing bands) (SC-002, FR-012).
 *
 * <p>Uses {@link MixedSameIdFixtureExtraction} to drive the REAL {@link JpaEntityExtractor} +
 * {@link JpaVersionStamper} over each module of the on-disk fixture (so the two same-id entity
 * artifacts carry REAL javax/jakarta stamps), then feeds both into the REAL
 * {@link IndexingCoordinator} two-phase dedup via a thin plugin carrying the REAL
 * {@link JpaHibernateRetrievalPlugin#versionConflictPlan()}. The band collision is detected at dedup,
 * which rewrites the survivor to {@code jpa-conflict} and registers a {@code path}-scope conflict keyed
 * at {@code min(relpath)} (= the lexicographically smaller {@code moduleA} relpath).
 */
class MixedVersionConflictTest {

    private static final String ENTITY_ID = "jpa.entity:com.acme.Patient";
    private static final String CONFLICT_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:path:" + MixedSameIdFixtureExtraction.RELPATH_A;

    @TempDir
    Path projectRoot;

    @Test
    void mixedSameIdSurfacesExactlyOneConflictWithStableIdAndSortedCandidateBands() {
        // Real-extracted, real-stamped same-id pair (javax under moduleA, jakarta under moduleB).
        List<Artifact> pair = MixedSameIdFixtureExtraction.sameIdEntityPair();
        IndexingManifest manifest = index(pair);

        // Exactly ONE framework_version_conflict diagnostic naming BOTH bands + BOTH paths.
        List<Diagnostic> conflicts = manifest.diagnostics().stream()
                .filter(d -> JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT.equals(d.code()))
                .toList();
        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).message())
                .contains("jpa-jakarta").contains("jpa-javax")
                .contains(MixedSameIdFixtureExtraction.RELPATH_A)
                .contains(MixedSameIdFixtureExtraction.RELPATH_B);

        // Survivor id unchanged (no version suffix), rewritten to the conflict band.
        Artifact survivor = survivor();
        assertThat(survivor.id()).isEqualTo(ENTITY_ID);
        assertThat(survivor.fields()).containsEntry("versionBand", "jpa-conflict");
        assertThat(survivor.fields()).containsEntry("versionConfidence", "HEURISTIC");
        assertThat(survivor.fields()).containsEntry("frameworkDecisionId", CONFLICT_ID);

        // The path-scope conflict record lists both candidate bands SORTED.
        FrameworkSelection conflict = manifest.frameworkSelections().get(CONFLICT_ID);
        assertThat(conflict).isNotNull();
        assertThat(conflict.candidateBands()).containsExactly("jpa-jakarta", "jpa-javax");

        // BOTH original file-scope decisions remain in the store snapshot (persisted to the manifest).
        Map<String, FrameworkSelection> selections = manifest.frameworkSelections();
        assertThat(selections).containsKey(
                "jpa-hibernate:jakarta-persistence:persistence-api:file:" + MixedSameIdFixtureExtraction.RELPATH_A);
        assertThat(selections).containsKey(
                "jpa-hibernate:jakarta-persistence:persistence-api:file:" + MixedSameIdFixtureExtraction.RELPATH_B);
    }

    private IndexingManifest index(List<Artifact> artifacts) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(MixedSameIdFixtureExtraction.conflictPlugin(artifacts))).index(projectRoot);
    }

    private Artifact survivor() {
        List<Artifact> artifacts = new java.util.ArrayList<>();
        new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts()
                .forEach(artifacts::add);
        return artifacts.stream().filter(a -> ENTITY_ID.equals(a.id())).findFirst().orElseThrow();
    }
}
