package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031/T037 — FR-007: declared configSchema for java-source.
 *
 * <p>java-source declares a LOCKED *.java default for filePatterns (no user override in v1, C-1).
 * The configSchema entry declares the key as locked/read-only so agents can discover the default
 * without being able to override it.
 */
class JavaSourceConfigSchemaTest {

    private final PluginDescriptor descriptor = new JavaSourceRetrievalPlugin().descriptor();

    @Test
    void configSchemaIsDeclared() {
        // java-source declares ONE locked schema entry (C-1) plus, since feature 490, the referencesType
        // switch. DISTINCT from siblings: configSchemaDeclaredSetContainsFilePatterns owns membership;
        // filePatternsIsListString owns the valueType/default — here we pin cardinality + key identity only.
        assertThat(descriptor.configSchema())
                .extracting(PluginConfigKey::key)
                .containsExactly("filePatterns", "referencesType");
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
        // The default is *.java (locked)
        assertThat(fp.defaultValue()).isEqualTo("*.java");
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
