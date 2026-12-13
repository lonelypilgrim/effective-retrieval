package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 100 — PluginDescriptor carries configSchema as its LAST component;
 * back-compat 14-arg overload defaults it to List.of().
 */
class PluginDescriptorConfigSchemaTest {

    private static final PluginConfigKey FILE_PATTERNS_KEY =
            new PluginConfigKey("filePatterns", "list<string>", null, "File name glob patterns");
    private static final PluginConfigKey EXTENSIONS_KEY =
            new PluginConfigKey("extensions", "list<string>", List.of(".ftl"), "Legacy extension list");

    // --- 15-arg (full) constructor carries configSchema ---

    @Test
    void fullConstructorCarriesConfigSchema() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "struts-xml", "0.1.0",
                List.of(), List.of(),
                List.of("struts.action"), List.of(),
                List.of("struts-xml.malformed_settings"),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of("struts-xml.xml-extractor"),
                List.of(FILE_PATTERNS_KEY));

        assertThat(descriptor.configSchema()).hasSize(1);
        assertThat(descriptor.configSchema().get(0).key()).isEqualTo("filePatterns");
    }

    @Test
    void fullConstructorWithMultipleSchemaKeys() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "freemarker", "0.1.0",
                List.of(), List.of(),
                List.of("ftl.template"), List.of(),
                List.of("freemarker.malformed_settings"),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(),
                List.of(FILE_PATTERNS_KEY, EXTENSIONS_KEY));

        assertThat(descriptor.configSchema()).hasSize(2);
        assertThat(descriptor.configSchema()).extracting(PluginConfigKey::key)
                .containsExactly("filePatterns", "extensions");
    }

    @Test
    void fullConstructorWithEmptySchema() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "tests-junit", "0.1.0",
                List.of(), List.of(),
                List.of(), List.of(),
                List.of(),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(),
                List.of());

        assertThat(descriptor.configSchema()).isEmpty();
    }

    // --- 14-arg back-compat overload defaults configSchema to List.of() ---

    @Test
    void backCompatOverloadDefaultsConfigSchemaToEmpty() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "legacy-plugin", "0.1.0",
                List.of(), List.of(),
                List.of("artifact.kind"), List.of(),
                List.of("legacy.malformed_settings"),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of());

        assertThat(descriptor.configSchema()).isEmpty();
    }

    @Test
    void tenArgConvenienceOverloadDefaultsConfigSchemaToEmpty() {
        // The 10-arg convenience ctor is used by ~50 test fixtures; it must compile
        // unchanged and default configSchema to List.of().
        PluginDescriptor descriptor = new PluginDescriptor(
                "test-plugin", "0.1.0",
                List.of(), List.of(),
                List.of(), List.of(),
                List.of(),
                List.of(), List.of(), List.of());

        assertThat(descriptor.configSchema()).isEmpty();
    }

    // --- configSchema is immutable (copied defensively) ---

    @Test
    void configSchemaIsImmutable() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "test", "0.1.0",
                List.of(), List.of(),
                List.of(), List.of(),
                List.of(),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(),
                List.of(FILE_PATTERNS_KEY));

        assertThat(descriptor.configSchema()).isUnmodifiable();
    }

    @Test
    void nullConfigSchemaBecomesEmpty() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "test", "0.1.0",
                List.of(), List.of(),
                List.of(), List.of(),
                List.of(),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(),
                null);

        assertThat(descriptor.configSchema()).isEmpty();
    }

    // --- configSchema schema key fields are exact ---

    @Test
    void configSchemaKeyTypeDefaultDescriptionAreExact() {
        PluginConfigKey key = new PluginConfigKey("filePatterns", "list<string>",
                List.of("struts.xml", "struts-*.xml"), "Glob patterns for Struts config files");

        PluginDescriptor descriptor = new PluginDescriptor(
                "struts-xml", "0.1.0",
                List.of(), List.of(),
                List.of(), List.of(),
                List.of(),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(),
                List.of(key));

        PluginConfigKey retrieved = descriptor.configSchema().get(0);
        assertThat(retrieved.key()).isEqualTo("filePatterns");
        assertThat(retrieved.valueType()).isEqualTo("list<string>");
        assertThat(retrieved.defaultValue()).isEqualTo(List.of("struts.xml", "struts-*.xml"));
        assertThat(retrieved.description()).isEqualTo("Glob patterns for Struts config files");
    }

    // --- determinism: repeated access returns identical list ---

    @Test
    void configSchemaIsDeterministic() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "test", "0.1.0",
                List.of(), List.of(),
                List.of(), List.of(),
                List.of(),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(),
                List.of(FILE_PATTERNS_KEY));

        assertThat(descriptor.configSchema()).isEqualTo(descriptor.configSchema());
        assertThat(descriptor.configSchema()).hasSize(1);
    }
}
