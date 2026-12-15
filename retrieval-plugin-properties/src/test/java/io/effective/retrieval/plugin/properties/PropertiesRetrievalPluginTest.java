package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 067 — the properties plugin is discoverable via ServiceLoader and declares ONLY what it
 * produces.
 */
class PropertiesRetrievalPluginTest {

    @Test
    void serviceLoaderDiscoversPropertiesPluginExactlyOnce() {
        List<String> ids = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(provider -> provider.get().descriptor().id())
                .filter("properties"::equals)
                .toList();
        assertThat(ids).containsExactly("properties");
    }

    @Test
    void descriptorDeclaresOnlyProducedOutput() {
        RetrievalPlugin plugin = propertiesPlugin();
        PluginDescriptor descriptor = plugin.descriptor();

        assertThat(descriptor.id()).isEqualTo("properties");
        // Feature 288: db.table is now ALSO produced (config-SQL persistence sink).
        assertThat(descriptor.artifactKinds())
                .containsExactly("config.property", MigrationRiskFields.KIND, "db.table");
        assertThat(descriptor.linkTypes())
                .containsExactly("configures", MigrationRiskFields.HAS_RISK, "reads", "writes");
        assertThat(descriptor.diagnostics()).containsExactly(
                "properties.malformed",
                "properties.malformed_settings",
                "properties.no_roots_match",
                "properties.unsafe_path",
                "properties.defaults_displaced",
                "properties.discovery_limited", "properties.discovery_changed",
                // Feature 100 FR-013: unknown-key diagnostic.
                "properties.unknown_setting",
                // Feature 288: config-SQL table-reference diagnostics.
                "sqlconfig.dynamic_sql_unresolved",
                "sqlconfig.value_truncated");
        // Feature 162 (FR-005): PER_FILE_SAFE appended to the existing property-model capability.
        assertThat(descriptor.capabilities()).containsExactlyInAnyOrder("config.property-model",
                io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE);
        assertThat(descriptor.required()).isEmpty();
        assertThat(plugin.artifactExtractors()).hasSize(1);
        // Feature 288: +SqlConfigTableLinkExtractor.
        assertThat(plugin.linkExtractors()).hasSize(3);
        assertThat(plugin.roleClassifiers()).isEmpty();
        // Feature 288: TWO integration rules (one per direction), so neither is undocumented.
        assertThat(descriptor.integrations()).extracting(
                io.effective.retrieval.core.api.model.PluginIntegrationRule::id)
                .contains("config-sql-to-table-reads", "config-sql-to-table-writes");
    }

    private RetrievalPlugin propertiesPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("properties"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("properties RetrievalPlugin not discovered"));
    }
}
