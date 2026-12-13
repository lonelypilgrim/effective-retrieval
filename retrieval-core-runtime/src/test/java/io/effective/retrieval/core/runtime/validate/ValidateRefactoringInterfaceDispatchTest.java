package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US2 (T027/T028) — the SeverityMatrix cell-dispatch resolves {@code java.interface} to the
 * type (class) cells, and the still-unsupported-kind rejection updates its hint to name {@code java.interface}
 * among the supported kinds (FR-012). The new-hint assertions are a DISTINCT positive test, kept OUT of the
 * parity baseline (the rejection-hint text legitimately changes).
 */
class ValidateRefactoringInterfaceDispatchTest {

    private final ValidateRefactoringReadModel model = new ValidateRefactoringReadModel();

    @Test
    void severityMatrixResolvesInterfaceToTheTypeCells() {
        // The interface row mirrors the class row: DELETE injection/bean-config/mybatis = BREAKING;
        // RENAME injection = REVIEW (by-type-wiring ambiguity); calls/tests = REVIEW both.
        assertThat(SeverityMatrix.severity(SeverityMatrix.KIND_INTERFACE, ChangeType.DELETE,
                SeverityMatrix.Domains.SPRING_INJECTION)).contains(Severity.BREAKING);
        assertThat(SeverityMatrix.severity(SeverityMatrix.KIND_INTERFACE, ChangeType.RENAME,
                SeverityMatrix.Domains.SPRING_INJECTION)).contains(Severity.REVIEW);
        assertThat(SeverityMatrix.severity(SeverityMatrix.KIND_INTERFACE, ChangeType.DELETE,
                SeverityMatrix.Domains.MYBATIS_MAPPER)).contains(Severity.BREAKING);
        assertThat(SeverityMatrix.severity(SeverityMatrix.KIND_INTERFACE, ChangeType.RENAME,
                SeverityMatrix.Domains.JAVA_CALLER)).contains(Severity.REVIEW);
        // A signature-change is method-only: the interface (a type) yields the — cell.
        assertThat(SeverityMatrix.severity(SeverityMatrix.KIND_INTERFACE, ChangeType.SIGNATURE_CHANGE,
                SeverityMatrix.Domains.SPRING_INJECTION)).isEqualTo(Optional.empty());
    }

    @Test
    void kindInterfaceConstantIsPinned() {
        assertThat(SeverityMatrix.KIND_INTERFACE).isEqualTo("java.interface");
    }

    @Test
    void stillUnsupportedKindKeepsRejectionAndHintNamesInterface() {
        GraphSnapshot snapshot = ValidateRefactoringFixtures.builder()
                .add("java.field:org.x.Foo#bar", "java.field", "bar", "Foo.java")
                .build();

        ValidationResult result = model.validate(snapshot, "java.field:org.x.Foo#bar", ChangeType.DELETE,
                null, null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_KIND);
        assertThat(result.recoveryHint()).isEqualTo(ValidationResult.UNSUPPORTED_KIND_HINT);
        // FR-012: the hint now names java.interface among the supported kinds.
        assertThat(ValidationResult.UNSUPPORTED_KIND_HINT).contains("java.interface");
        assertThat(ValidationResult.UNSUPPORTED_KIND_HINT).contains("java.class");
        assertThat(result.safe()).isFalse();
    }
}
