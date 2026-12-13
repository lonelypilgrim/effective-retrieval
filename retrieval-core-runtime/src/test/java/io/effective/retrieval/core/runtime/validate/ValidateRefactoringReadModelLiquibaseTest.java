package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T030 (TQ item 3, C1) — a db.table with incoming changeset.creates_table + delete → ≥1 BREAKING
 * liquibase finding (EXACT) with changeset evidence; rename → BREAKING; a table with no changeset/maps_to →
 * findings=[], SAFE with liquibase reported checked.
 */
class ValidateRefactoringReadModelLiquibaseTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot tableWithChangesets() {
        return ValidateRefactoringFixtures.builder()
                .add("db.table:ALLERGY", "db.table", "ALLERGY", "schema.xml")
                .add("liquibase.changeset:c1", "liquibase.changeset", "c1", "changelog.xml")
                .add("liquibase.changeset:c2", "liquibase.changeset", "c2", "changelog.xml")
                .link("liquibase.changeset:c1", "db.table:ALLERGY", "changeset.creates_table", Confidence.EXACT)
                .link("liquibase.changeset:c2", "db.table:ALLERGY", "changeset.creates_table", Confidence.EXACT)
                .build();
    }

    private List<Finding> liquibase(GraphSnapshot g, ChangeType change) {
        return readModel.validate(g, "db.table:ALLERGY", change, null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.LIQUIBASE)).toList();
    }

    @Test
    void tableDeleteEmitsBreakingLiquibaseFindingsWithChangesetEvidence() {
        List<Finding> findings = liquibase(tableWithChangesets(), ChangeType.DELETE);
        assertThat(findings).hasSize(2);
        assertThat(findings).extracting(Finding::dependentId)
                .containsExactly("liquibase.changeset:c1", "liquibase.changeset:c2");
        assertThat(findings).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.confidence()).isEqualTo("EXACT");
            assertThat(f.evidence().sourcePath()).isEqualTo("liquibase/schema.xml");
        });
    }

    @Test
    void tableRenameAlsoBreaksTheChangesets() {
        assertThat(liquibase(tableWithChangesets(), ChangeType.RENAME))
                .allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void tableWithNoChangesetOrMappingIsSafeWithLiquibaseChecked() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("db.table:ORPHAN", "db.table", "ORPHAN", "schema.xml").build();
        ValidationResult result = readModel.validate(g, "db.table:ORPHAN", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.findings()).isEmpty();
        assertThat(result.overall()).isEqualTo(Severity.SAFE);
        // liquibase is an EVALUATED domain for db.table (not advisory) — it is simply empty here.
        assertThat(result.uncheckedDomains()).doesNotContain("liquibase");
    }
}
