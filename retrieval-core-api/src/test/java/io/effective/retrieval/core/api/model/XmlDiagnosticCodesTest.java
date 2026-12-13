package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class XmlDiagnosticCodesTest {
    @Test
    void exposesExactXmlDiagnosticCodeStrings() {
        assertThat(codes()).containsExactly("xml.missing_required_attribute");
    }

    @Test
    void xmlCodesSatisfyNamespacedNameValidation() {
        assertThat(codes()).allSatisfy(code ->
                assertThat(NamespacedName.requireValid(code, "diagnostic code")).isEqualTo(code));
    }

    private List<String> codes() {
        return List.of(XmlDiagnosticCodes.MISSING_REQUIRED_ATTRIBUTE);
    }
}
