package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031/T037 — FR-007: declared configSchema for spring-beans.
 *
 * <p>spring-beans declares configSchema ONLY (schema only, no filePatterns migration, C-2).
 * It does not use the path-safety lambda dedup (excluded from FR-016). The schema declares
 * no filePatterns knob because spring-beans uses context::accepts bare (no name gate).
 *
 * <p>Spring-beans reads no plugin-specific keys beyond the framework keys (roots/include/exclude).
 * Therefore its configSchema is empty in v1 (schema-only declaration with no additional keys).
 */
class SpringBeansConfigSchemaTest {

    private final PluginDescriptor descriptor = new SpringBeansRetrievalPlugin().descriptor();

    @Test
    void configSchemaIsEmptyBecauseSpringBeansHasNoPluginSpecificKeys() {
        // spring-beans: schema only, no filePatterns migration (C-2). The plugin reads no
        // plugin-specific keys beyond the framework whitelist (roots/include/exclude), so its
        // configSchema is empty — the framework keys are whitelisted separately by the validator (O-2).
        // This is correct per spec: spring-beans gets schema declaration but no plugin keys in v1.
        assertThat(descriptor.configSchema())
                .as("spring-beans has no plugin-specific configSchema keys in v1 (C-2/schema-only)")
                .isEmpty();
    }

    @Test
    void unknownKeyValidationWouldBeSkippedForEmptySchema() {
        // FR-010: a plugin with empty configSchema is skipped by the validator (no false positives).
        // This test confirms the schema is empty, so the validator skips it.
        assertThat(descriptor.configSchema()).isEmpty();
    }

    private Set<String> keySet() {
        return descriptor.configSchema().stream()
                .map(PluginConfigKey::key)
                .collect(Collectors.toSet());
    }
}
