package io.effective.retrieval.plugin.js;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031 — FR-007: declared configSchema key set == keys the plugin actually reads.
 * javascript reads: filePatterns (new), extensions (legacy sugar), maxFileSizeBytes (size cap).
 * maxFileSizeBytes was missed at first and caught by the post-100 OpenMRS benchmark when the
 * validator flagged a real-world profile — keep this set in lockstep with the extractor reads.
 */
class JavaScriptConfigSchemaTest {

    private final PluginDescriptor descriptor = new JavaScriptRetrievalPlugin().descriptor();

    @Test
    void configSchemaIsDeclared() {
        assertThat(descriptor.configSchema()).isNotEmpty();
    }

    @Test
    void configSchemaDeclaredSetEqualsKeysRead() {
        Set<String> declared = keySet();
        assertThat(declared).containsExactlyInAnyOrder("filePatterns", "extensions", "maxFileSizeBytes");
    }

    @Test
    void maxFileSizeBytesIsIntegerWithExtractorDefault() {
        PluginConfigKey max = descriptor.configSchema().stream()
                .filter(k -> "maxFileSizeBytes".equals(k.key()))
                .findFirst()
                .orElseThrow();
        assertThat(max.valueType()).isEqualTo("integer");
        assertThat(max.defaultValue()).isEqualTo(JavaScriptFileExtractor.DEFAULT_MAX_FILE_SIZE_BYTES);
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

    @Test
    void realWorldMaxFileSizeBytesSettingIsNotFlaggedAsUnknown() {
        // Regression for the post-100 OpenMRS benchmark finding: a profile setting
        // pluginSettings.javascript.maxFileSizeBytes must validate cleanly.
        java.util.List<io.effective.retrieval.core.api.model.Diagnostic> sink = new java.util.ArrayList<>();

        io.effective.retrieval.core.api.plugin.sdk.PluginConfigValidator.validate(
                "javascript", descriptor, java.util.Map.of("maxFileSizeBytes", 524288), sink::add);

        assertThat(sink).isEmpty();
    }

    private Set<String> keySet() {
        return descriptor.configSchema().stream()
                .map(PluginConfigKey::key)
                .collect(Collectors.toSet());
    }
}
