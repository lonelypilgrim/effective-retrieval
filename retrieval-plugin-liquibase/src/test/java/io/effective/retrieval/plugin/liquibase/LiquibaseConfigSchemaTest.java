package io.effective.retrieval.plugin.liquibase;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031 — FR-007: declared configSchema key set == keys the plugin actually reads.
 * liquibase reads: filePatterns (entry-point discovery only, I-6), changelogs, searchPath.
 */
class LiquibaseConfigSchemaTest {

    private final PluginDescriptor descriptor = new LiquibaseRetrievalPlugin().descriptor();

    @Test
    void configSchemaIsDeclared() {
        assertThat(descriptor.configSchema()).isNotEmpty();
    }

    @Test
    void configSchemaDeclaredSetEqualsKeysRead() {
        Set<String> declared = keySet();
        assertThat(declared).containsExactlyInAnyOrder("filePatterns", "changelogs", "searchPath");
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
    void changelogsIsListString() {
        PluginConfigKey cl = descriptor.configSchema().stream()
                .filter(k -> "changelogs".equals(k.key()))
                .findFirst()
                .orElseThrow();
        assertThat(cl.valueType()).isEqualTo("list<string>");
    }

    @Test
    void searchPathIsListString() {
        PluginConfigKey sp = descriptor.configSchema().stream()
                .filter(k -> "searchPath".equals(k.key()))
                .findFirst()
                .orElseThrow();
        assertThat(sp.valueType()).isEqualTo("list<string>");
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
