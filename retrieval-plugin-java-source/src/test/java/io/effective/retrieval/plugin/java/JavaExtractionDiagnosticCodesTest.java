package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.NamespacedName;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;

class JavaExtractionDiagnosticCodesTest {
    @Test
    void diagnosticCodesAreStableNamespacedContracts() {
        assertThat(codes()).containsExactly(
                "profile.source_root_fallback",
                "profile.source_root_missing",
                "io.parse_failure",
                "io.read_failure",
                "java.traversal_failure",
                "java.reduced_evidence_precision",
                "java.unsupported_construct",
                "java.unresolved_project_reference",
                "java.ambiguous_call_reference",
                "java.call_resolution_fallback",
                "java.call_evidence_reduced_precision",
                "java.call_receiver_unresolved",
                "java.external_dependency_target"
        );
    }

    @Test
    void diagnosticCodesPassCoreNamespacedValidation() {
        assertThat(codes())
                .allSatisfy(code -> assertThatCode(() -> NamespacedName.requireValid(code, "diagnostic code"))
                        .doesNotThrowAnyException());
    }

    @Test
    void diagnosticsUseSharedOperationalOrJavaSpecificNamespaceAndDoNotReuseRawExceptionNames() {
        assertThat(codes())
                .allSatisfy(code -> assertThat(code.startsWith("profile.") || code.startsWith("io.") || code.startsWith("java.")).isTrue())
                .doesNotContain(
                        "IOException",
                        "ParseProblemException",
                        "RuntimeException",
                        "missing_root",
                        "parse_failed"
                );
    }

    private List<String> codes() {
        return List.of(
                JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                JavaExtractionDiagnosticCodes.PARSE_FAILURE,
                JavaExtractionDiagnosticCodes.READ_FAILURE,
                JavaExtractionDiagnosticCodes.TRAVERSAL_FAILURE,
                JavaExtractionDiagnosticCodes.REDUCED_EVIDENCE_PRECISION,
                JavaExtractionDiagnosticCodes.UNSUPPORTED_CONSTRUCT,
                JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK,
                JavaExtractionDiagnosticCodes.CALL_EVIDENCE_REDUCED_PRECISION,
                JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED,
                JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET
        );
    }
}
