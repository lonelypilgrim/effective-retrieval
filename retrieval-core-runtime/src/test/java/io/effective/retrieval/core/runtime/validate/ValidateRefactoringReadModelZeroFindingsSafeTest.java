package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T021 (TQ item 6 + item 11 SAFE-reachability half, C-C) — a private leaf java.method with zero
 * incoming calls/tests → findings=[], overall=SAFE, uncheckedDomains non-empty (names absent-plugin +
 * reflection + default-bean-naming + by-type wiring + java-field-references); advisory does NOT downgrade.
 */
class ValidateRefactoringReadModelZeroFindingsSafeTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    @Test
    void privateLeafMethodIsSafeWithNonEmptyAdvisorySurface() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Svc#helper()", "java.method", "helper", "Svc.java").build();
        ValidationResult result = readModel.validate(g, "java.method:org.x.Svc#helper()", ChangeType.DELETE,
                null, null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(result.findings()).isEmpty();
        assertThat(result.overall()).isEqualTo(Severity.SAFE);
        assertThat(result.safe()).isTrue();
        assertThat(result.uncheckedDomains()).contains(
                "reflection",
                "spring.default-bean-naming",
                "wiring.by-type-vs-by-name",
                "java.field-references",
                "mybatis.mapper.not-present-in-index",
                "struts.action.not-present-in-index",
                "freemarker.template-refs");
    }
}
