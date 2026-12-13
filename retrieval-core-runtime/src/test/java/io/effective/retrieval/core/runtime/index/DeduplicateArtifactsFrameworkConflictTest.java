package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeduplicateArtifactsFrameworkConflictTest {
    @TempDir
    Path projectRoot;

    private static final String CONFLICT_ID =
            "jpa-hibernate:jakarta-persistence:persistence-api:path:moduleA/src/main/java/com/acme/Patient.java";

    private Artifact entity(String relpath, String band) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("versionBand", band);
        fields.put("versionConfidence", "INFERRED");
        fields.put("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:" + relpath);
        Evidence ev = new Evidence("jpa-hibernate", relpath, 1, 2, "Patient", "namespace", Confidence.INFERRED);
        return new Artifact("jpa.entity:com.acme.Patient", "jpa.entity", "root", "Patient",
                "com.acme.Patient", "Patient entity", "Patient", relpath, fields, "jpa-hibernate", "gen-1",
                List.of(ev));
    }

    private RetrievalPlugin conflictPlugin(List<Artifact> artifacts) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("jpa-hibernate", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifacts);
            }

            @Override
            public Optional<VersionConflictPlan> versionConflictPlan() {
                return Optional.of(new VersionConflictPlan("jpa-conflict", Confidence.HEURISTIC,
                        "jpa-hibernate", "jakarta-persistence", "persistence-api",
                        "jpa-hibernate.framework_version_conflict"));
            }
        };
    }

    private IndexingCoordinator coordinator(RetrievalPlugin plugin) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugin));
    }

    private Artifact retained(Path root) {
        List<Artifact> artifacts = new java.util.ArrayList<>();
        new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root)).artifacts()
                .forEach(artifacts::add);
        return artifacts.stream()
                .filter(a -> a.id().equals("jpa.entity:com.acme.Patient"))
                .findFirst().orElseThrow();
    }

    @Test
    void conflictingBandsSurfaceConflictRewriteSurvivorAndRegisterPathDecision() {
        // Two same-id entities with DIFFERING bands; survivor is the first occurrence (moduleB), but the
        // conflict id is keyed at min(relpath) (moduleA).
        Artifact survivor = entity("moduleB/src/main/java/com/acme/Patient.java", "jpa-jakarta");
        Artifact other = entity("moduleA/src/main/java/com/acme/Patient.java", "jpa-javax");
        IndexingManifest manifest = coordinator(conflictPlugin(List.of(survivor, other))).index(projectRoot);

        // Exactly ONE conflict WARN naming both bands + both paths.
        List<Diagnostic> conflicts = manifest.diagnostics().stream()
                .filter(d -> d.code().equals("jpa-hibernate.framework_version_conflict"))
                .toList();
        assertThat(conflicts).hasSize(1);
        Diagnostic conflict = conflicts.get(0);
        assertThat(conflict.message())
                .contains("jpa-jakarta").contains("jpa-javax")
                .contains("moduleA/src/main/java/com/acme/Patient.java")
                .contains("moduleB/src/main/java/com/acme/Patient.java");

        // Survivor artifact rewritten to the sentinel band + path-scope decision id.
        Artifact retained = retained(projectRoot);
        assertThat(retained.fields().get("versionBand")).isEqualTo("jpa-conflict");
        assertThat(retained.fields().get("versionConfidence")).isEqualTo("HEURISTIC");
        assertThat(retained.fields().get("frameworkDecisionId")).isEqualTo(CONFLICT_ID);

        // Path-scope CONFLICT decision registered in the manifest store with SORTED candidate bands.
        FrameworkSelection registered = manifest.frameworkSelections().get(CONFLICT_ID);
        assertThat(registered).isNotNull();
        assertThat(registered.candidateBands()).containsExactly("jpa-jakarta", "jpa-javax");
    }

    @Test
    void identicalBandsDedupNormallyNoConflict() {
        Artifact a = entity("moduleB/src/main/java/com/acme/Patient.java", "jpa-jakarta");
        Artifact b = entity("moduleA/src/main/java/com/acme/Patient.java", "jpa-jakarta");
        IndexingManifest manifest = coordinator(conflictPlugin(List.of(a, b))).index(projectRoot);

        assertThat(manifest.diagnostics())
                .noneMatch(d -> d.code().equals("jpa-hibernate.framework_version_conflict"));
        Artifact retained = retained(projectRoot);
        // Identical-band dedup keeps today's behavior: the band stays, occurrence count merges.
        assertThat(retained.fields().get("versionBand")).isEqualTo("jpa-jakarta");
        assertThat(retained.fields().get("duplicateOccurrenceCount")).hasToString("2");
        assertThat(manifest.frameworkSelections()).doesNotContainKey(CONFLICT_ID);
    }
}
