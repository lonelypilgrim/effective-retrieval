package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class IoDiagnosticCodesTest {
    @Test
    void exposesExactIoDiagnosticCodeStrings() {
        assertThat(codes()).containsExactly(
                "io.parse_failure",
                "io.read_failure"
        );
    }

    @Test
    void ioCodesSatisfyNamespacedNameValidation() {
        assertThat(codes()).allSatisfy(code ->
                assertThat(NamespacedName.requireValid(code, "diagnostic code")).isEqualTo(code));
    }

    private List<String> codes() {
        return List.of(
                IoDiagnosticCodes.PARSE_FAILURE,
                IoDiagnosticCodes.READ_FAILURE
        );
    }
}
