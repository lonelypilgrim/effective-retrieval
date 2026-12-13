package io.effective.retrieval.core.runtime.validate;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 151 T009 — {@link ValidationResult} envelope: status/hint constants, SAFE rule, no SAFE on error. */
class ValidationResultTest {

    @Test
    void statusAndHintConstantsArePinned() {
        assertThat(ValidationResult.STATUS_OK).isEqualTo("ok");
        assertThat(ValidationResult.STATUS_UNSUPPORTED_KIND).isEqualTo("validation.unsupported_subject_kind");
        assertThat(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE)
                .isEqualTo("validation.unsupported_change_type");
        assertThat(ValidationResult.STATUS_NOT_INDEXED).isEqualTo("validate_refactoring.not_indexed");
        assertThat(ValidationResult.UNSUPPORTED_KIND_HINT).contains("java.class", "java.field");
        assertThat(ValidationResult.UNSUPPORTED_CHANGE_TYPE_HINT).contains("signature-change", "move");
        assertThat(ValidationResult.NOT_INDEXED_HINT).contains("index");
    }

    @Test
    void okWithZeroFindingsIsSafe() {
        ValidationResult result = okResult(Severity.SAFE, List.of());
        assertThat(result.ok()).isTrue();
        assertThat(result.safe()).isTrue();
    }

    @Test
    void okWithFindingsIsNotSafe() {
        Finding finding = new Finding("liquibase", Severity.BREAKING, "EXACT", "db.table:x", "db.table",
                "changeset.creates_table", List.of(), new Finding.Evidence("c.xml", 5, 5), "n", "r");
        ValidationResult result = okResult(Severity.BREAKING, List.of(finding));
        assertThat(result.ok()).isTrue();
        assertThat(result.safe()).isFalse();
        assertThat(result.overall()).isEqualTo(Severity.BREAKING);
    }

    @Test
    void errorEnvelopesCarryNullOverallAndAreNeverSafe() {
        for (String status : List.of(ValidationResult.STATUS_UNSUPPORTED_KIND,
                ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE, ValidationResult.STATUS_NOT_INDEXED,
                ValidationResult.STATUS_SUBJECT_NOT_FOUND)) {
            ValidationResult error = new ValidationResult(status, "hint", null, null, null, List.of(),
                    false, 0, null, Map.of(), Map.of(), List.of(), List.of(), null, null, null);
            assertThat(error.ok()).as(status).isFalse();
            assertThat(error.safe()).as(status).isFalse();
            assertThat(error.overall()).as(status).isNull();
        }
    }

    @Test
    void collectionsDefaultToEmptyImmutable() {
        ValidationResult result = new ValidationResult(ValidationResult.STATUS_OK, null, null, "rename",
                Severity.SAFE, null, false, 0, null, null, null, null, null, null, "g", "g");
        assertThat(result.findings()).isEmpty();
        assertThat(result.uncheckedDomains()).isEmpty();
        assertThat(result.missingEvidence()).isEmpty();
        assertThat(result.byDomain()).isEmpty();
        assertThat(result.bySeverity()).isEmpty();
    }

    private static ValidationResult okResult(Severity overall, List<Finding> findings) {
        return new ValidationResult(ValidationResult.STATUS_OK, null,
                new ValidationResult.Subject("java.class:x", "x", "x", "java.class", null, "X.java", 1, 1,
                        "EXACT"),
                "rename", overall, findings, false, 0, null, Map.of(), Map.of(), List.of("reflection"),
                List.of(), null, "gen", "gen");
    }
}
