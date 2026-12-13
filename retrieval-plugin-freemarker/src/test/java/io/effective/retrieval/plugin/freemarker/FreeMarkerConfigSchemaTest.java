package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031 — FR-007: declared configSchema key set == keys the plugin actually reads.
 * freemarker reads: filePatterns (new), extensions (legacy sugar), scriptSrcInterpolationPrefixes.
 */
class FreeMarkerConfigSchemaTest {

    private final PluginDescriptor descriptor = new FreeMarkerRetrievalPlugin().descriptor();

    @Test
    void configSchemaIsDeclared() {
        assertThat(descriptor.configSchema()).isNotEmpty();
    }

    @Test
    void configSchemaDeclaredSetEqualsKeysRead() {
        Set<String> declared = keySet();
        assertThat(declared).containsExactlyInAnyOrder(
                "filePatterns",
                "extensions",
                "scriptSrcInterpolationPrefixes");
    }

    @Test
    void filePatternsIsListString() {
        PluginConfigKey fp = descriptor.configSchema().stream()
                .filter(k -> "filePatterns".equals(k.key()))
                .findFirst()
                .orElseThrow();
        assertThat(fp.valueType()).isEqualTo("list<string>");
    }

    @Test
    void extensionsIsListString() {
        PluginConfigKey ex = descriptor.configSchema().stream()
                .filter(k -> "extensions".equals(k.key()))
                .findFirst()
                .orElseThrow();
        assertThat(ex.valueType()).isEqualTo("list<string>");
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
