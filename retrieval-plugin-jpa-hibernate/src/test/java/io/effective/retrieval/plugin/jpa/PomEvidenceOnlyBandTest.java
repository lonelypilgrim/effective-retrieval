package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 122 boundary (FR-007/008/010): a literal POM dependency coordinate is EXACT VERSION evidence, but a
 * POM coordinate ALONE does NOT decide the persistence-API namespace band — only a file-local import or
 * an XML namespace does (FR-011 precedence). With NO decisive source/XML evidence and only a jakarta POM
 * coordinate present, the file-scope decision stays {@code jpa-unknown} at {@code HEURISTIC} (never a
 * guessed {@code jpa-jakarta}), while the literal POM {@code exactVersion} is retained as EXACT evidence
 * in the decision record for auditability.
 *
 * <p>This closes the gap left by {@link FileLocalEvidencePrecedenceTest} (which proves an import wins
 * OVER a disagreeing POM) by asserting what happens when there is NO import at all — a POM coordinate
 * cannot be promoted into a decided band.
 */
class PomEvidenceOnlyBandTest {

    private final PersistenceApiAxisResolver resolver = new PersistenceApiAxisResolver();

    @Test
    void jakartaPomCoordinateWithoutAnImportStaysUnknownButRetainsExactPomEvidence() {
        // A literal jakarta.persistence-api dependency version (EXACT) — but no decisive source import.
        VersionEvidence pom = new VersionEvidence(VersionEvidence.EvidenceSource.BUILD, null, null,
                "jakarta.persistence:jakarta.persistence-api", "3.1.0", null,
                "jakarta.persistence:jakarta.persistence-api", "pom.xml",
                new VersionScope(VersionScope.ScopeType.PROJECT, "."), Confidence.EXACT);

        FrameworkSelection selection =
                resolver.resolveUnknown("src/main/resources/com/acme/Patient.hbm.xml", List.of(pom));

        // The band is NOT promoted to jpa-jakarta from a POM coordinate alone — it stays the unknown
        // sentinel at HEURISTIC (no overclaim, FR-010).
        assertThat(selection.versionBand()).isEqualTo("jpa-unknown");
        assertThat(selection.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(selection.candidateBands()).isEmpty();

        // The literal POM exactVersion survives as EXACT evidence in the record (auditability, FR-008).
        VersionEvidence retained = selection.evidenceRefs().stream()
                .filter(e -> e.sourceType() == VersionEvidence.EvidenceSource.BUILD)
                .findFirst().orElseThrow();
        assertThat(retained.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(retained.exactVersion()).isEqualTo("3.1.0");
    }

    @Test
    void unresolvedPropertyPomCoordinateStaysUnknownAndRetainsInferredEvidence() {
        // A managed/unresolved ${...} version is INFERRED version evidence — still cannot decide the band.
        VersionEvidence pom = new VersionEvidence(VersionEvidence.EvidenceSource.BUILD, null, null,
                "jakarta.persistence:jakarta.persistence-api", null, "${jakarta.persistence.version}",
                "jakarta.persistence:jakarta.persistence-api", "pom.xml",
                new VersionScope(VersionScope.ScopeType.PROJECT, "."), Confidence.INFERRED);

        FrameworkSelection selection =
                resolver.resolveUnknown("src/main/resources/com/acme/Patient.hbm.xml", List.of(pom));

        assertThat(selection.versionBand()).isEqualTo("jpa-unknown");
        assertThat(selection.confidence()).isEqualTo(Confidence.HEURISTIC);
        VersionEvidence retained = selection.evidenceRefs().stream()
                .filter(e -> e.sourceType() == VersionEvidence.EvidenceSource.BUILD)
                .findFirst().orElseThrow();
        assertThat(retained.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(retained.inferredRange()).isEqualTo("${jakarta.persistence.version}");
    }
}
