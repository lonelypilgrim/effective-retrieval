package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (b) — the testdef plugin descriptor: declares exactly what it produces, is discovered
 * by ServiceLoader, and emits NO {@code reads}/{@code writes} (so the per-plugin reads/writes parity
 * tests stay untouched).
 */
class OfbizTestdefRetrievalPluginTest {

    @Test
    void descriptorDeclaresOnlyProducedOutput() {
        PluginDescriptor descriptor = new OfbizTestdefRetrievalPlugin().descriptor();

        assertThat(descriptor.id()).isEqualTo("ofbiz-testdef");
        assertThat(descriptor.artifactKinds())
                .containsExactly("test.suite.junit", "test.junit.method");
        assertThat(descriptor.linkTypes()).containsExactly("tests");
        assertThat(descriptor.linkTypes()).doesNotContain("reads", "writes");
        assertThat(descriptor.diagnostics()).containsExactly(
                "tests.production_target_unresolved",
                "ofbiz.testdef.external_class",
                "tests.recall_incomplete",
                "ofbiz.testdef.xml_parse_failure");
        assertThat(descriptor.required()).isEmpty();
    }

    @Test
    void pluginIsDiscoverableByServiceLoader() {
        boolean found = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .anyMatch(p -> "ofbiz-testdef".equals(p.descriptor().id()));

        assertThat(found).isTrue();
    }
}
