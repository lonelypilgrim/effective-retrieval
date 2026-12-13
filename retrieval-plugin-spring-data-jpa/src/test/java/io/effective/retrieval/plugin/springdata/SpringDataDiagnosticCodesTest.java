package io.effective.retrieval.plugin.springdata;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T008 (FND) — the namespaced {@code springdata.*} diagnostic codes are a stable, closed set exposed via
 * {@link SpringDataDiagnosticCodes#all()}, with a stable PRODUCER. Every code is asserted exactly so the
 * descriptor-conformance guard (T023) can assert {@code descriptor.diagnostics() == all()}.
 */
class SpringDataDiagnosticCodesTest {

    @Test
    void producerIsStableAndNamespaced() {
        assertThat(SpringDataDiagnosticCodes.PRODUCER).isEqualTo("spring-data-jpa");
    }

    @Test
    void allExposesExactlyTheClosedNamespacedCodeSet() {
        assertThat(SpringDataDiagnosticCodes.all())
                .containsExactlyInAnyOrder(
                        "springdata.entity_unresolved",
                        "springdata.repository_hierarchy_unresolved",
                        "springdata.file_too_large",
                        "springdata.parse_failure",
                        // unknown_setting is CORE-emitted as <pluginId>.unknown_setting, so it is namespaced
                        // by the plugin id (spring-data-jpa), NOT the springdata artifact prefix.
                        "spring-data-jpa.unknown_setting");
    }

    @Test
    void everyCodeIsNamespacedAndMatchesTheCodeRegex() {
        for (String code : SpringDataDiagnosticCodes.all()) {
            // Plugin-emitted codes use the springdata.* prefix; the core-emitted unknown_setting uses the
            // plugin-id prefix (spring-data-jpa.*) — both are validly namespaced and regex-conformant.
            assertThat(code).matches("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_]*)*");
            assertThat(code.startsWith("springdata.") || code.startsWith("spring-data-jpa."))
                    .as("code %s is namespaced under springdata. or spring-data-jpa.", code)
                    .isTrue();
        }
    }

    @Test
    void allIsAClosedImmutableSetWithNoDuplicates() {
        List<String> codes = SpringDataDiagnosticCodes.all();
        assertThat(codes).doesNotHaveDuplicates();
        // The two link-resolution diagnostics are the load-bearing honesty codes.
        assertThat(codes).contains("springdata.entity_unresolved",
                "springdata.repository_hierarchy_unresolved");
    }
}
