package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feature 148: source-status evidence remains additive to feature-146 content-match evidence. */
class ContentMatchEvidenceGeneratedStatusTest {

    @Test
    void twoArgumentConstructorDefaultsSourceStatusToUnspecified() {
        ContentMatchEvidence evidence =
                new ContentMatchEvidence(ContentMatchRole.DEFINES, "  concept_class  ");

        assertThat(evidence.role()).isEqualTo(ContentMatchRole.DEFINES);
        assertThat(evidence.matchedTable()).isEqualTo("concept_class");
        assertThat(evidence.sourceStatus()).isEqualTo(ContentSourceStatus.UNSPECIFIED);
    }

    @Test
    void explicitSourceStatusValuesArePreserved() {
        ContentMatchEvidence primary =
                new ContentMatchEvidence(ContentMatchRole.DEFINES, "concept_class", ContentSourceStatus.PRIMARY);
        ContentMatchEvidence generated =
                new ContentMatchEvidence(ContentMatchRole.REFERENCES, "concept_class", ContentSourceStatus.GENERATED);

        assertThat(primary.sourceStatus()).isEqualTo(ContentSourceStatus.PRIMARY);
        assertThat(generated.sourceStatus()).isEqualTo(ContentSourceStatus.GENERATED);
    }
}
