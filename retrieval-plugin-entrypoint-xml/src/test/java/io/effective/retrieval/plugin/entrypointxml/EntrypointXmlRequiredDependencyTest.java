package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDependency;
import org.junit.jupiter.api.Test;

/**
 * Feature 261 (T028a, FR-016) — the plugin declares its mandatory Java-indexing substrate as a NON-optional
 * required PLUGIN dependency on {@code java-source} in its descriptor, so the platform's lifecycle evaluation
 * fails fast (a {@code plugin.required_missing:java-source} record) instead of silently producing partial
 * results when Java indexing is absent. This asserts the manifest-visible declaration directly (the platform
 * PluginLifecycleService enforces it from this declaration).
 */
class EntrypointXmlRequiredDependencyTest {

    @Test
    void declaresNonOptionalJavaSourcePluginDependency() {
        var descriptor = new EntrypointXmlRetrievalPlugin().descriptor();

        assertThat(descriptor.required()).anySatisfy(dep -> {
            assertThat(dep.type()).isEqualTo("PLUGIN");
            assertThat(dep.id()).isEqualTo("java-source");
            assertThat(dep.optional()).isFalse();
        });
        // Sanity: the dependency carries an explicit degrade-behavior note (auditability).
        PluginDependency javaSource = descriptor.required().stream()
                .filter(d -> "java-source".equals(d.id())).findFirst().orElseThrow();
        assertThat(javaSource.degradeBehavior()).isNotBlank();
    }
}
