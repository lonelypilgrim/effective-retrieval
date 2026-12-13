package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 122 T037 [US1]: graph-fixture integration over the {@code jakarta-entity/}, {@code javax-entity/},
 * {@code unknown-entity/} fixtures (SC-001, SC-005, quickstart §2-3).
 *
 * <p>Drives the plugin's real artifact extractors through a coordinator-style wired
 * {@link ExtractionContext} (the same store-injection + budgeted-emit path the
 * {@code IndexingCoordinator} uses) and asserts each entity artifact's exact
 * {@code versionBand}/{@code versionConfidence}/{@code frameworkDecisionId} =
 * {@code jpa-hibernate:jakarta-persistence:persistence-api:file:<relpath>}, plus the unknown
 * diagnostic COUNT.
 */
class JpaVersionBandFixtureIntegrationTest {

    private static final String FIXTURES = "src/test/resources/fixtures/";

    @Test
    void jakartaFixtureStampsJakartaBandWithFileScopeDecisionId() {
        Result result = indexJava("jakarta-entity");
        Artifact entity = entity(result.artifacts());

        assertThat(entity.fields()).containsEntry("versionBand", "jpa-jakarta");
        assertThat(entity.fields()).containsEntry("versionConfidence", "INFERRED");
        assertThat(entity.fields()).containsEntry("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/java/com/acme/Patient.java");
    }

    @Test
    void javaxFixtureStampsJavaxBandWithFileScopeDecisionId() {
        Result result = indexJava("javax-entity");
        Artifact entity = entity(result.artifacts());

        assertThat(entity.fields()).containsEntry("versionBand", "jpa-javax");
        assertThat(entity.fields()).containsEntry("versionConfidence", "INFERRED");
        assertThat(entity.fields()).containsEntry("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/java/com/acme/Patient.java");
    }

    @Test
    void unknownFixtureStampsUnknownBandAndEmitsExactlyOneUnknownDiagnostic() {
        Result result = indexHbm("unknown-entity");
        Artifact entity = entity(result.artifacts());

        assertThat(entity.fields()).containsEntry("versionBand", "jpa-unknown");
        assertThat(entity.fields()).containsEntry("versionConfidence", "HEURISTIC");
        assertThat(entity.fields()).containsEntry("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/resources/com/acme/Patient.hbm.xml");

        long unknownCount = result.diagnostics().stream()
                .filter(d -> "jpa-hibernate.framework_version_unknown".equals(d.code()))
                .count();
        assertThat(unknownCount).isEqualTo(1);
    }

    private Result indexJava(String fixture) {
        return index(fixture, 0);
    }

    private Result indexHbm(String fixture) {
        return index(fixture, 1);
    }

    /** Runs ONE plugin artifact extractor (0 = java entities, 1 = HBM) over the on-disk fixture. */
    private Result index(String fixture, int extractorIndex) {
        Path project = Paths.get(FIXTURES + fixture).toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-it", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        ArtifactExtractor extractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(extractorIndex);
        List<Artifact> artifacts = new ArrayList<>(extractor.extract(project, context));
        return new Result(artifacts, context.diagnostics());
    }

    private Artifact entity(List<Artifact> artifacts) {
        return artifacts.stream().filter(a -> "jpa.entity".equals(a.kind())).findFirst().orElseThrow();
    }

    private record Result(List<Artifact> artifacts, List<io.effective.retrieval.core.api.model.Diagnostic> diagnostics) {
    }
}
