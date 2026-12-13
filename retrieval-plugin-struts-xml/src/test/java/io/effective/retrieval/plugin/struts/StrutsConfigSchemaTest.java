package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031 — FR-007: declared configSchema key set == keys the plugin actually reads.
 * Applies to struts-xml (which also reads resolveByActionPath, actionPathPatterns, filePatterns
 * in addition to the framework keys).
 */
class StrutsConfigSchemaTest {

    private final PluginDescriptor descriptor = new StrutsXmlRetrievalPlugin().descriptor();

    @Test
    void configSchemaIsDeclared() {
        assertThat(descriptor.configSchema())
                .as("struts-xml must declare a non-empty configSchema (FR-007)")
                .isNotEmpty();
    }

    @Test
    void configSchemaContainsFilePatterns() {
        Set<String> keys = keySet();
        assertThat(keys).contains("filePatterns");
    }

    @Test
    void configSchemaContainsResolveByActionPath() {
        // StrutsSettings.from reads resolveByActionPath (feature 070)
        Set<String> keys = keySet();
        assertThat(keys).contains("resolveByActionPath");
    }

    @Test
    void configSchemaContainsActionPathPatterns() {
        // StrutsSettings.from reads actionPathPatterns (feature 070)
        Set<String> keys = keySet();
        assertThat(keys).contains("actionPathPatterns");
    }

    @Test
    void configSchemaDeclaredSetEqualsKeysRead() {
        // The plugin reads exactly: filePatterns, resolveByActionPath, actionPathPatterns
        // (roots/include/exclude are framework keys, whitelisted separately by the validator)
        Set<String> declared = keySet();
        assertThat(declared).containsExactlyInAnyOrder("filePatterns", "resolveByActionPath", "actionPathPatterns");
    }

    @Test
    void configSchemaEntriesHaveRequiredFields() {
        for (PluginConfigKey key : descriptor.configSchema()) {
            assertThat(key.key()).as("key must not be blank").isNotBlank();
            assertThat(key.valueType()).as("valueType for " + key.key()).isNotBlank();
            assertThat(key.description()).as("description for " + key.key()).isNotBlank();
        }
    }

    @Test
    void filePatternsIsListString() {
        PluginConfigKey fp = descriptor.configSchema().stream()
                .filter(k -> "filePatterns".equals(k.key()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("filePatterns not declared"));
        assertThat(fp.valueType()).isEqualTo("list<string>");
    }

    private Set<String> keySet() {
        return descriptor.configSchema().stream()
                .map(PluginConfigKey::key)
                .collect(Collectors.toSet());
    }
}
