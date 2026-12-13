package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class RoleClassificationDiagnosticCodesTest {
    @Test
    void exposesExactRoleClassificationCodes() {
        assertThat(codes()).containsExactly(
                "role.classification_unknown",
                "role.classification_invalid",
                "role.classification_ambiguous",
                "role.classification_failed");
    }

    @Test
    void everyCodeIsAValidNamespacedName() {
        assertThat(codes()).allSatisfy(code ->
                assertThat(NamespacedName.requireValid(code, "diagnostic code")).isEqualTo(code));
    }

    private List<String> codes() {
        return List.of(
                RoleClassificationDiagnosticCodes.UNKNOWN,
                RoleClassificationDiagnosticCodes.INVALID,
                RoleClassificationDiagnosticCodes.AMBIGUOUS,
                RoleClassificationDiagnosticCodes.FAILED);
    }
}
