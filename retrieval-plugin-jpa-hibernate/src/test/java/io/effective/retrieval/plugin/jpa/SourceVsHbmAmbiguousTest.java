package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 122 T052 [US2]: source-vs-HBM disagreement for the same entity FQN (FR-003a, I-1). The
 * {@code hbm-vs-source/} fixture declares {@code com.acme.Order} both as a jakarta source
 * {@code @Entity} (band {@code jpa-jakarta}) and as an HBM {@code <class>} (band {@code jpa-unknown},
 * since HBM carries no persistence-API namespace in v1).
 *
 * <p><b>Realized mechanism / deviation from the literal task wording:</b> a {@code .java} file and a
 * {@code .hbm.xml} file have DIFFERENT relpaths, so the two writes land on DIFFERENT
 * {@code :file:<relpath>} store keys and can NOT collide on a single file-scope key. The
 * file-scope-key conflict-aware {@code resolve(...)} path therefore does not fire here. Instead the two
 * same-id ({@code jpa.entity:com.acme.Order}) artifacts meet at DEDUP — the only point two same-id
 * artifacts converge — where the band disagreement surfaces as exactly ONE cross-id
 * {@code framework_version_conflict} (FR-012), keyed at {@code min(relpath)}. This is the faithful,
 * physically-realizable expression of FR-003a/I-1's intent ("the disagreement surfaces, not silently
 * collapses"); same-file-scope {@code framework_version_ambiguous} is reserved for two writes that
 * genuinely share a relpath (see {@link SameFileAmbiguousTest}). T-HBM-RELPATH guarantees the HBM
 * relpath is bare and comparable here (see {@link HbmBareRelpathTest}).
 */
class SourceVsHbmAmbiguousTest {

    private static final String FIXTURE = "src/test/resources/fixtures/hbm-vs-source";
    private static final String ENTITY_ID = "jpa.entity:com.acme.Order";
    private static final String SOURCE_RELPATH = "src/main/java/com/acme/Order.java";
    private static final String HBM_RELPATH = "src/main/resources/com/acme/Order.hbm.xml";

    @TempDir
    Path projectRoot;

    @Test
    void sourceVsHbmDisagreementSurfacesExactlyOneConflict() {
        List<Artifact> pair = extractSameIdPair();
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(conflictPlugin(pair))).index(projectRoot);

        // Exactly ONE conflict naming both bands; the disagreement is surfaced, not collapsed.
        List<io.effective.retrieval.core.api.model.Diagnostic> conflicts = manifest.diagnostics().stream()
                .filter(d -> JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT.equals(d.code()))
                .toList();
        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).message()).contains("jpa-jakarta").contains("jpa-unknown");

        // min(relpath): "src/main/java/..." < "src/main/resources/..." → the source relpath.
        String conflictId = "jpa-hibernate:jakarta-persistence:persistence-api:path:" + SOURCE_RELPATH;
        FrameworkSelection conflict = manifest.frameworkSelections().get(conflictId);
        assertThat(conflict).isNotNull();
        assertThat(conflict.candidateBands()).containsExactly("jpa-jakarta", "jpa-unknown");
    }

    /** Real-extract Order from source (jakarta) and from HBM (unknown) into one same-id pair. */
    private List<Artifact> extractSameIdPair() {
        Path project = Paths.get(FIXTURE).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-hbm-it", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        Artifact source = extract(project, context, 0, SOURCE_RELPATH);
        Artifact hbm = extract(project, context, 1, HBM_RELPATH);
        return List.of(source, hbm);
    }

    private Artifact extract(Path project, ExtractionContext context, int extractorIndex, String expectedRelpath) {
        ArtifactExtractor extractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(extractorIndex);
        Artifact entity = extractor.extract(project, context).stream()
                .filter(a -> ENTITY_ID.equals(a.id()))
                .findFirst().orElseThrow();
        // The fixture is laid out so the natural relpaths already match; assert as a self-check.
        assertThat(entity.sourceLocation()).isEqualTo(expectedRelpath);
        return entity;
    }

    private io.effective.retrieval.core.api.plugin.RetrievalPlugin conflictPlugin(List<Artifact> artifacts) {
        VersionConflictPlan plan = new JpaHibernateRetrievalPlugin().versionConflictPlan().orElseThrow();
        List<Artifact> copy = new ArrayList<>(artifacts);
        return new io.effective.retrieval.core.api.plugin.RetrievalPlugin() {
            @Override
            public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
                return new io.effective.retrieval.core.api.model.PluginDescriptor("jpa-hibernate", "0.1.0",
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> copy);
            }

            @Override
            public Optional<VersionConflictPlan> versionConflictPlan() {
                return Optional.of(plan);
            }
        };
    }
}
