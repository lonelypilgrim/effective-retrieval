package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class SharedDiagnosticNamespaceContractTest {
    @Test
    void sharedDiagnosticNamespacesAreClosedToCoreOwnedCodes() {
        Set<String> closedSharedCodes = Set.of(
                IoDiagnosticCodes.PARSE_FAILURE,
                IoDiagnosticCodes.READ_FAILURE,
                ProfileDiagnosticCodes.SOURCE_ROOT_MISSING,
                ProfileDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                XmlDiagnosticCodes.MISSING_REQUIRED_ATTRIBUTE
        );

        assertThat(closedSharedCodes).containsExactlyInAnyOrder(
                "io.parse_failure",
                "io.read_failure",
                "profile.source_root_missing",
                "profile.source_root_fallback",
                "xml.missing_required_attribute"
        );
        assertThat(closedSharedCodes)
                .allSatisfy(code -> assertThat(namespaceOf(code))
                        .isIn("io", "profile", "xml"));
        // Plugins MAY NOT emit codes in these namespaces unless they appear in this closed list.
        // A future cross-plugin contract test should load all registered plugin descriptors and fail
        // if any plugin declares a shared-namespace code not in this list.
    }

    private String namespaceOf(String code) {
        return code.substring(0, code.indexOf('.'));
    }
}
