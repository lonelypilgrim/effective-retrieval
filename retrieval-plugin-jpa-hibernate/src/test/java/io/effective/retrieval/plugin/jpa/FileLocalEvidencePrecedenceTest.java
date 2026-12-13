package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 122 T035 [US1]: FR-011 precedence (US1 AS-4).
 *
 * <p>A file-local decisive import wins over broader project POM dependency evidence for THAT file's
 * band, while the literal POM {@code exactVersion} is RETAINED as EXACT evidence in the decision
 * record. Here the file imports {@code javax} while the POM declares a literal {@code jakarta}
 * coordinate: the band follows the file (jpa-javax), and the EXACT pom evidence survives.
 */
class FileLocalEvidencePrecedenceTest {

    private final PersistenceApiAxisResolver resolver = new PersistenceApiAxisResolver();

    @Test
    void fileLocalImportWinsButPomExactVersionRetainedAsEvidence() {
        VersionEvidence pom = new VersionEvidence(VersionEvidence.EvidenceSource.BUILD, null, null,
                "jakarta.persistence:jakarta.persistence-api", "3.1.0", null,
                "jakarta.persistence:jakarta.persistence-api", "pom.xml",
                new VersionScope(VersionScope.ScopeType.PROJECT, "."), Confidence.EXACT);

        FrameworkSelection selection = resolver.resolveFromAnnotation(
                "javax.persistence.Entity", "src/main/java/com/acme/Patient.java", List.of(pom));

        // File-local decisive import wins for the band.
        assertThat(selection.versionBand()).isEqualTo("jpa-javax");
        assertThat(selection.confidence()).isEqualTo(Confidence.INFERRED);
        // The literal POM exactVersion is retained as EXACT evidence in the decision record.
        VersionEvidence retained = selection.evidenceRefs().stream()
                .filter(e -> e.sourceType() == VersionEvidence.EvidenceSource.BUILD)
                .findFirst().orElseThrow();
        assertThat(retained.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(retained.exactVersion()).isEqualTo("3.1.0");
    }
}
