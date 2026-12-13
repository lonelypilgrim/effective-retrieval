package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 122 T034 [US1]: unknown-band behavior (FR-010, SC-005, D13).
 *
 * <p>An entity with no decisive namespace evidence resolves to {@code versionBand=jpa-unknown}
 * with the lowest-confidence {@code HEURISTIC} sentinel, a PRESENT file-scope
 * {@code frameworkDecisionId}, and exactly ONE {@code jpa-hibernate.framework_version_unknown}
 * INFO diagnostic — the COUNT is asserted. Never a guessed decided band.
 */
class JpaUnknownBandTest {

    private final PersistenceApiAxisResolver resolver = new PersistenceApiAxisResolver();

    @Test
    void resolverUnknownSelectionUsesSentinelBandAndFileScopeId() {
        String relpath = "src/main/resources/com/acme/Patient.hbm.xml";
        FrameworkSelection selection = resolver.resolveUnknown(relpath, List.of());

        assertThat(selection.versionBand()).isEqualTo("jpa-unknown");
        assertThat(selection.confidence().name()).isEqualTo("HEURISTIC");
        assertThat(selection.conflictState()).isEqualTo(ConflictState.NONE);
        assertThat(selection.frameworkDecisionId())
                .isEqualTo("jpa-hibernate:jakarta-persistence:persistence-api:file:" + relpath);
    }

    @Test
    void hbmEntityWithoutNamespaceEmitsExactlyOneUnknownDiagnostic(@TempDir Path project) throws IOException {
        JpaFixtureProject.writeHibernateMapping(project, "src/main/resources/com/acme/Patient.hbm.xml", """
                <?xml version="1.0"?>
                <hibernate-mapping package="com.acme">
                  <class name="Patient" table="patient">
                  </class>
                </hibernate-mapping>
                """);

        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        ExtractionContext context = new ExtractionContext(JpaFixtureProject.profile(project), query -> null);
        context.setFrameworkSelectionStore(store);

        List<Artifact> artifacts = new HibernateMappingArtifactExtractor().extract(project, context);

        Artifact entity = artifacts.stream().filter(a -> "jpa.entity".equals(a.kind())).findFirst().orElseThrow();
        assertThat(entity.fields()).containsEntry("versionBand", "jpa-unknown");
        assertThat(entity.fields()).containsEntry("versionConfidence", "HEURISTIC");
        assertThat(entity.fields()).containsKey("frameworkDecisionId");

        long unknownCount = context.diagnostics().stream()
                .filter(d -> "jpa-hibernate.framework_version_unknown".equals(d.code()))
                .filter(d -> d.severity() == DiagnosticSeverity.INFO)
                .count();
        assertThat(unknownCount).isEqualTo(1);
    }
}
