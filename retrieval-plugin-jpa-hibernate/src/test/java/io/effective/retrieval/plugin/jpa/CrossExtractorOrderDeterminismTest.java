package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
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
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * 122 T058 [US4]: T-DET-CROSS (data-model §13, D6). A same-id ({@code jpa.entity:com.acme.Order})
 * conflict where one occurrence comes from {@link JpaEntityExtractor} ({@code *.java}, band jakarta) and
 * the other from {@link HibernateMappingArtifactExtractor} ({@code *.hbm.xml}, band unknown).
 *
 * <p>RANDOMIZE the cross-extractor / cross-plugin ARRIVAL ORDER (and re-run repeatedly with a seeded
 * shuffle) and assert the IDENTICAL {@code path}-scope conflict decision id every time. This is the
 * exact scenario {@code min(relpath)} (D6) exists for — first-arrival survivor identity is NOT
 * order-stable across extractors, but {@code min(relpath)} is.
 */
class CrossExtractorOrderDeterminismTest {

    private static final String FIXTURE = "src/test/resources/fixtures/hbm-vs-source";
    private static final String ENTITY_ID = "jpa.entity:com.acme.Order";
    // min(relpath): "src/main/java/..." < "src/main/resources/..." → the source (.java) relpath.
    private static final String EXPECTED_CONFLICT_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:path:src/main/java/com/acme/Order.java";

    @TempDir
    Path workspace;

    @Test
    void crossExtractorArrivalOrderYieldsIdenticalPathScopeConflictId() throws java.io.IOException {
        Artifact sourceEntity = extract(0); // JpaEntityExtractor → jakarta
        Artifact hbmEntity = extract(1);    // HibernateMappingArtifactExtractor → unknown

        Random random = new Random(424242L);
        for (int iteration = 0; iteration < 50; iteration++) {
            List<Artifact> arrival = new ArrayList<>(List.of(sourceEntity, hbmEntity));
            Collections.shuffle(arrival, random); // randomize cross-extractor/cross-plugin arrival order
            String conflictId = indexAndReadConflictId(arrival, iteration);
            assertThat(conflictId)
                    .as("iteration %d arrival=%s", iteration,
                            arrival.stream().map(Artifact::sourceLocation).toList())
                    .isEqualTo(EXPECTED_CONFLICT_ID);
        }
    }

    /** Real-extract Order from the given extractor index over the fixture. */
    private Artifact extract(int extractorIndex) {
        Path project = Paths.get(FIXTURE).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-cross", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        ArtifactExtractor extractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(extractorIndex);
        return extractor.extract(project, context).stream()
                .filter(a -> ENTITY_ID.equals(a.id()))
                .findFirst().orElseThrow();
    }

    private String indexAndReadConflictId(List<Artifact> arrival, int iteration) throws java.io.IOException {
        Path root = java.nio.file.Files.createDirectories(workspace.resolve("run-" + iteration));
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(plugin(arrival))).index(root);
        return manifest.frameworkSelections().keySet().stream()
                .filter(id -> id.contains(":path:"))
                .findFirst().orElseThrow();
    }

    private RetrievalPlugin plugin(List<Artifact> arrival) {
        VersionConflictPlan plan = new JpaHibernateRetrievalPlugin().versionConflictPlan().orElseThrow();
        List<Artifact> copy = new ArrayList<>(arrival);
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("jpa-hibernate", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((r, c) -> copy);
            }

            @Override
            public Optional<VersionConflictPlan> versionConflictPlan() {
                return Optional.of(plan);
            }
        };
    }
}
