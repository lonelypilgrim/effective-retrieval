package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T031 (TQ item 13, I-B) — jpa.entity rename → jpa.mapping REVIEW; jpa.entity delete → BREAKING;
 * db.table rename (same maps_to from the table side) → jpa.mapping + liquibase BREAKING.
 */
class ValidateRefactoringReadModelEntityVsTableTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot graph() {
        return ValidateRefactoringFixtures.builder()
                .add("jpa.entity:org.x.Patient", "jpa.entity", "Patient", "Patient.java")
                .add("db.table:PATIENT", "db.table", "PATIENT", "schema.xml")
                .add("liquibase.changeset:c1", "liquibase.changeset", "c1", "changelog.xml")
                .link("jpa.entity:org.x.Patient", "db.table:PATIENT", "maps_to", Confidence.EXACT)
                .link("liquibase.changeset:c1", "db.table:PATIENT", "changeset.creates_table", Confidence.EXACT)
                .build();
    }

    @Test
    void entityRenameMapsToIsReview() {
        List<Finding> mapping = readModel.validate(graph(), "jpa.entity:org.x.Patient", ChangeType.RENAME,
                null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.JPA_MAPPING)).toList();
        assertThat(mapping).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.REVIEW);
            assertThat(f.confidence()).isEqualTo("EXACT");
            assertThat(f.dependentId()).isEqualTo("db.table:PATIENT");
            assertThat(f.note()).contains("entity name is derived");
        });
    }

    @Test
    void entityDeleteMapsToIsBreaking() {
        List<Finding> mapping = readModel.validate(graph(), "jpa.entity:org.x.Patient", ChangeType.DELETE,
                null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.JPA_MAPPING)).toList();
        assertThat(mapping).singleElement().satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void tableRenameMapsToAndLiquibaseAreBothBreaking() {
        List<Finding> findings = readModel.validate(graph(), "db.table:PATIENT", ChangeType.RENAME,
                null, null, null, true).findings();
        Finding mapping = findings.stream().filter(f -> f.domain().equals(Domains.JPA_MAPPING))
                .findFirst().orElseThrow();
        Finding liquibase = findings.stream().filter(f -> f.domain().equals(Domains.LIQUIBASE))
                .findFirst().orElseThrow();
        assertThat(mapping.severity()).isEqualTo(Severity.BREAKING);
        assertThat(mapping.dependentId()).isEqualTo("jpa.entity:org.x.Patient");
        assertThat(liquibase.severity()).isEqualTo(Severity.BREAKING);
    }
}
