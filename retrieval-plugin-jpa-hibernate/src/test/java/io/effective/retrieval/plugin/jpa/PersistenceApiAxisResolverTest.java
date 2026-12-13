package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 122 T033 [US1]: band-resolution unit tests for {@link PersistenceApiAxisResolver} (FR-007/008).
 *
 * <p>EXACT assertions on band id + confidence. A jakarta import yields band {@code jpa-jakarta}
 * with the import FACT recorded as {@code EXACT} evidence but the DERIVED band confidence only
 * {@code INFERRED}; javax yields {@code jpa-javax}/{@code INFERRED}. A literal local dependency
 * version is {@code EXACT} evidence; an unresolved {@code ${...}} is {@code INFERRED}. A band is
 * NEVER {@code EXACT} solely from a source import.
 */
class PersistenceApiAxisResolverTest {

    private final PersistenceApiAxisResolver resolver = new PersistenceApiAxisResolver();

    private static final String RELPATH = "src/main/java/com/acme/Patient.java";

    @Test
    void jakartaImportYieldsJakartaBandInferredWithExactImportFactEvidence() {
        FrameworkSelection selection = resolver.resolveFromAnnotation(
                "jakarta.persistence.Entity", RELPATH, List.of());

        assertThat(selection.versionBand()).isEqualTo("jpa-jakarta");
        assertThat(selection.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(selection.frameworkDecisionId())
                .isEqualTo("jpa-hibernate:jakarta-persistence:persistence-api:file:" + RELPATH);
        assertThat(selection.conflictState()).isEqualTo(ConflictState.NONE);
        // The import FACT is recorded as EXACT evidence even though the derived band is INFERRED.
        VersionEvidence importEvidence = selection.evidenceRefs().stream()
                .filter(e -> e.sourceType() == VersionEvidence.EvidenceSource.SOURCE)
                .findFirst().orElseThrow();
        assertThat(importEvidence.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(importEvidence.marker()).isEqualTo("jakarta.persistence.Entity");
    }

    @Test
    void javaxImportYieldsJavaxBandInferred() {
        FrameworkSelection selection = resolver.resolveFromAnnotation(
                "javax.persistence.Entity", RELPATH, List.of());

        assertThat(selection.versionBand()).isEqualTo("jpa-javax");
        assertThat(selection.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void bandIsNeverExactSolelyFromImport() {
        FrameworkSelection jakarta = resolver.resolveFromAnnotation(
                "jakarta.persistence.Entity", RELPATH, List.of());
        FrameworkSelection javax = resolver.resolveFromAnnotation(
                "javax.persistence.Entity", RELPATH, List.of());

        assertThat(jakarta.confidence()).isNotEqualTo(Confidence.EXACT);
        assertThat(javax.confidence()).isNotEqualTo(Confidence.EXACT);
    }

    @Test
    void literalLocalDependencyVersionIsExactEvidence() {
        VersionEvidence pom = new VersionEvidence(VersionEvidence.EvidenceSource.BUILD, null, null,
                "jakarta.persistence:jakarta.persistence-api", "3.1.0", null,
                "jakarta.persistence:jakarta.persistence-api", "pom.xml",
                new VersionScope(VersionScope.ScopeType.PROJECT, "."), Confidence.EXACT);

        FrameworkSelection selection = resolver.resolveFromAnnotation(
                "jakarta.persistence.Entity", RELPATH, List.of(pom));

        VersionEvidence retained = selection.evidenceRefs().stream()
                .filter(e -> e.sourceType() == VersionEvidence.EvidenceSource.BUILD)
                .findFirst().orElseThrow();
        assertThat(retained.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(retained.exactVersion()).isEqualTo("3.1.0");
        // File-local import still decides the band (FR-011), but the band stays INFERRED.
        assertThat(selection.versionBand()).isEqualTo("jpa-jakarta");
        assertThat(selection.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void unresolvedManagedVersionIsInferredEvidence() {
        VersionEvidence pom = new VersionEvidence(VersionEvidence.EvidenceSource.BUILD, null, null,
                "jakarta.persistence:jakarta.persistence-api", null, "${jakarta.version}",
                "jakarta.persistence:jakarta.persistence-api", "pom.xml",
                new VersionScope(VersionScope.ScopeType.PROJECT, "."), Confidence.INFERRED);

        FrameworkSelection selection = resolver.resolveFromAnnotation(
                "jakarta.persistence.Entity", RELPATH, List.of(pom));

        VersionEvidence retained = selection.evidenceRefs().stream()
                .filter(e -> e.sourceType() == VersionEvidence.EvidenceSource.BUILD)
                .findFirst().orElseThrow();
        assertThat(retained.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(retained.inferredRange()).isEqualTo("${jakarta.version}");
    }
}
