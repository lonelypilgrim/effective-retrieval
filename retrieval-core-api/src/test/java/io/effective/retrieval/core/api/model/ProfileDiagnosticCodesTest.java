package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ProfileDiagnosticCodesTest {
    @Test
    void exposesExactProfileDiagnosticCodeStrings() {
        assertThat(codes()).containsExactly(
                "profile.source_root_missing",
                "profile.source_root_fallback",
                "profile.source_root_inferred",
                "profile.source_root_skipped"
        );
    }

    @Test
    void profileCodesSatisfyNamespacedNameValidation() {
        assertThat(codes()).allSatisfy(code ->
                assertThat(NamespacedName.requireValid(code, "diagnostic code")).isEqualTo(code));
    }

    private List<String> codes() {
        return List.of(
                ProfileDiagnosticCodes.SOURCE_ROOT_MISSING,
                ProfileDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                ProfileDiagnosticCodes.SOURCE_ROOT_INFERRED,
                ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED
        );
    }
}
