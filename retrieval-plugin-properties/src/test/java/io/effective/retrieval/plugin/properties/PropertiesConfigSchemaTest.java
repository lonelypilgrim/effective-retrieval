package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031/T037 — FR-007: declared configSchema for properties.
 *
 * <p>properties declares a LOCKED *.properties default for filePatterns (no user override in v1, C-1).
 */
class PropertiesConfigSchemaTest {

    private final PluginDescriptor descriptor = new PropertiesRetrievalPlugin().descriptor();

    @Test
    void configSchemaIsDeclared() {
        assertThat(descriptor.configSchema()).isNotEmpty();
    }

    @Test
    void configSchemaDeclaredSetContainsFilePatterns() {
        Set<String> declared = keySet();
        assertThat(declared).contains("filePatterns");
    }

    @Test
    void filePatternsIsListString() {
        PluginConfigKey fp = descriptor.configSchema().stream()
                .filter(k -> "filePatterns".equals(k.key()))
                .findFirst()
                .orElseThrow();
        assertThat(fp.valueType()).isEqualTo("list<string>");
        // The default is *.properties (locked)
        assertThat(fp.defaultValue()).isEqualTo("*.properties");
    }

    @Test
    void configSchemaEntriesHaveNonBlankFields() {
        for (PluginConfigKey key : descriptor.configSchema()) {
            assertThat(key.key()).isNotBlank();
            assertThat(key.valueType()).isNotBlank();
            assertThat(key.description()).isNotBlank();
        }
    }

    private Set<String> keySet() {
        return descriptor.configSchema().stream()
                .map(PluginConfigKey::key)
                .collect(Collectors.toSet());
    }
}
