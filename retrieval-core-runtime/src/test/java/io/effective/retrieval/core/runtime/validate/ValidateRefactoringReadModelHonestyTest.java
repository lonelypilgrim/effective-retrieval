package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T020 (TQ item 4, C-C) — every applicable domain ALWAYS evaluated; absent MyBatis/Struts
 * domains surface as advisory {@code *.not-present-in-index} and FreeMarker as advisory
 * {@code freemarker.template-refs}, never findings, never SAFE evidence; FR-009 enforced: overall =
 * max(findings), SAFE iff zero findings; a non-empty advisory list does NOT downgrade a zero-finding SAFE.
 */
class ValidateRefactoringReadModelHonestyTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    @Test
    void absentPluginDomainsAreAdvisoryNeverFindings() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Leaf", "java.class", "Leaf", "Leaf.java")
                .build();
        ValidationResult result = readModel.validate(g, "java.class:org.x.Leaf", ChangeType.DELETE,
                null, null, null, true);

        assertThat(result.uncheckedDomains()).contains(
                "mybatis.mapper.not-present-in-index",
                "struts.action.not-present-in-index",
                "freemarker.template-refs");
        assertThat(result.findings()).isEmpty();
        // The advisory domains must NEVER appear as a finding domain.
        assertThat(result.findings()).extracting(Finding::domain)
                .doesNotContainAnyElementsOf(result.uncheckedDomains());
    }

    @Test
    void overallIsMaxOfFindingsAndSafeIffZeroFindings() {
        GraphSnapshot zero = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Leaf", "java.class", "Leaf", "Leaf.java").build();
        assertThat(readModel.validate(zero, "java.class:org.x.Leaf", ChangeType.DELETE, null, null, null, true)
                .overall()).isEqualTo(Severity.SAFE);

        GraphSnapshot withBreaking = ValidateRefactoringFixtures.builder()
                .add("db.table:T", "db.table", "T", "schema.xml")
                .add("liquibase.changeset:c1", "liquibase.changeset", "c1", "changelog.xml")
                .link("liquibase.changeset:c1", "db.table:T", "changeset.creates_table", Confidence.EXACT)
                .build();
        assertThat(readModel.validate(withBreaking, "db.table:T", ChangeType.DELETE, null, null, null, true)
                .overall()).isEqualTo(Severity.BREAKING);
    }

    @Test
    void nonEmptyAdvisoryDoesNotDowngradeZeroFindingSafe() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Leaf#m()", "java.method", "m", "Leaf.java").build();
        ValidationResult result = readModel.validate(g, "java.method:org.x.Leaf#m()", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.uncheckedDomains()).isNotEmpty();
        assertThat(result.safe()).isTrue();
        assertThat(result.overall()).isEqualTo(Severity.SAFE);
    }

    @Test
    void uncheckedDomainsAreDeterministicallySorted() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Leaf", "java.class", "Leaf", "Leaf.java").build();
        ValidationResult result = readModel.validate(g, "java.class:org.x.Leaf", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.uncheckedDomains()).isSorted();
    }
}
