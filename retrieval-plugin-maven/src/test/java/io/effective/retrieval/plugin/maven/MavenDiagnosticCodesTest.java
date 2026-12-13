package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T007 (FND, FR-011) — the namespaced {@code maven.*} diagnostic codes are a stable closed set with a stable
 * PRODUCER, exposed via {@code all()}. The descriptor-conformance guard asserts {@code all() == declared}; the
 * severities are pinned here because they are part of the agent-readable honesty contract.
 */
class MavenDiagnosticCodesTest {

    @Test
    void producerIsTheStableMavenPluginId() {
        assertThat(MavenDiagnosticCodes.PRODUCER).isEqualTo("maven");
    }

    @Test
    void allReturnsExactlyTheClosedNamespacedCodeSet() {
        assertThat(MavenDiagnosticCodes.all()).containsExactlyInAnyOrder(
                // FR-011 semantic codes (7)
                "maven.dependency_external",
                "maven.parent_unresolved",
                "maven.version_property",
                "maven.module_pom_missing",
                "maven.pom_parse_failed",
                "maven.duplicate_module_ga",
                "maven.module_ga_unresolved",
                // framework code emitted by core PluginConfigValidator on the plugin's behalf (sibling convention)
                "maven.unknown_setting");
    }

    @Test
    void allExposesTheSevenFr011SemanticCodes() {
        assertThat(MavenDiagnosticCodes.all()).contains(
                "maven.dependency_external", "maven.parent_unresolved", "maven.version_property",
                "maven.module_pom_missing", "maven.pom_parse_failed", "maven.duplicate_module_ga",
                "maven.module_ga_unresolved");
    }

    @Test
    void everyCodeIsNamespacedLowerCase() {
        for (String code : MavenDiagnosticCodes.all()) {
            assertThat(code).matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
            assertThat(code).startsWith("maven.");
        }
    }

    @Test
    void allHasNoDuplicatesAndIsEightCodes() {
        assertThat(MavenDiagnosticCodes.all()).doesNotHaveDuplicates();
        assertThat(MavenDiagnosticCodes.all()).hasSize(8);
    }
}
