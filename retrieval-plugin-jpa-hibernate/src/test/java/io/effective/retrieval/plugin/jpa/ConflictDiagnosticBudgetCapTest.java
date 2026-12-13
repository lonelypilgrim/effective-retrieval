package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 122 boundary (SC-003 "no unbounded diagnostics", FR-012/RC-006): when MORE same-id band conflicts
 * occur than the {@code FRAMEWORK_VERSION_SAMPLE_LIMIT} (25), the emitted
 * {@code framework_version_conflict} diagnostic stream is BOUNDED at the sample limit — NOT one per
 * conflict — and the remainder is summarised once. Here 30 distinct {@code jpa.entity} ids each collide
 * javax-vs-jakarta at dedup; the coordinator's conflict {@code DiagnosticBudget} emits exactly 25
 * sampled WARNs and one {@link DiagnosticSummary} reporting {@code sampled=25, omitted=5, total=30}.
 *
 * <p>This de-risks the SC-003 "adds no unbounded per-file diagnostic output" release clause by proving
 * the conflict path participates in the existing sampler at scale.
 */
class ConflictDiagnosticBudgetCapTest {

    private static final int CONFLICTS = 30;
    private static final int LIMIT = JpaVersionDiagnosticCodes.SAMPLE_LIMIT; // 25

    @TempDir
    Path projectRoot;

    @Test
    void thirtyConflictsEmitExactlyTheSampleLimitAndOneSummary() {
        List<Artifact> pairs = new ArrayList<>();
        for (int i = 0; i < CONFLICTS; i++) {
            // Each FQN collides: javax under moduleA-i, jakarta under moduleB-i, distinct relpaths.
            pairs.add(stampedEntity("com.acme.E" + i, "jpa-javax",
                    "moduleA" + i + "/src/main/java/com/acme/E" + i + ".java"));
            pairs.add(stampedEntity("com.acme.E" + i, "jpa-jakarta",
                    "moduleB" + i + "/src/main/java/com/acme/E" + i + ".java"));
        }

        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(conflictPlugin(pairs))).index(projectRoot);

        // The emitted (sampled) conflict diagnostics are CAPPED at the sample limit — not 30.
        long emitted = manifest.diagnostics().stream()
                .filter(d -> JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT.equals(d.code()))
                .count();
        assertThat(emitted).isEqualTo(LIMIT);

        // Exactly one summary reports the full tally: sampled=25, omitted=5, total=30.
        List<DiagnosticSummary> summaries = manifest.diagnosticSummaries().stream()
                .filter(s -> JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT.equals(s.code()))
                .toList();
        assertThat(summaries).hasSize(1);
        DiagnosticSummary summary = summaries.get(0);
        assertThat(summary.sampledCount()).isEqualTo(LIMIT);
        assertThat(summary.omittedCount()).isEqualTo(CONFLICTS - LIMIT);
        assertThat(summary.totalCount()).isEqualTo(CONFLICTS);
    }

    private static Artifact stampedEntity(String fqn, String band, String relpath) {
        Map<String, Object> fields = Map.of("versionBand", band, "versionConfidence", "INFERRED",
                "frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:" + relpath);
        Evidence evidence = new Evidence("jpa-hibernate", relpath, 1, 1, "@Entity", "entity",
                Confidence.INFERRED);
        return new Artifact("jpa.entity:" + fqn, "jpa.entity", null, fqn, fqn, "entity " + fqn, "",
                relpath, fields, "jpa-hibernate", "jpa-122-generation", List.of(evidence));
    }

    /** A thin plugin returning the pre-stamped pairs verbatim with the REAL version-conflict plan. */
    private static RetrievalPlugin conflictPlugin(List<Artifact> artifacts) {
        VersionConflictPlan plan = new JpaHibernateRetrievalPlugin().versionConflictPlan().orElseThrow();
        List<Artifact> copy = new ArrayList<>(artifacts);
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("jpa-hibernate", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> copy);
            }

            @Override
            public Optional<VersionConflictPlan> versionConflictPlan() {
                return Optional.of(plan);
            }
        };
    }
}
