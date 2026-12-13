package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginIntegrationRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * T100 — the descriptor contract: id/version, produced kind/link types, the 6 FULL diagnostic codes,
 * the two PROJECT_WIDE integration rules, and the filePatterns config key. Also asserts the plugin is
 * discoverable via ServiceLoader (SPI registration).
 */
class OfbizRetrievalPluginDescriptorTest {

    private final PluginDescriptor descriptor = new OfbizRetrievalPlugin().descriptor();

    @Test
    void identityKindsAndLinkTypes() {
        assertThat(descriptor.id()).isEqualTo("ofbiz-entity");
        // Feature 504 bumped the version so upgraded installs re-extract; pin "not the 503 value".
        assertThat(descriptor.version()).isNotEqualTo("0.1.0");
        assertThat(descriptor.artifactKinds()).containsExactly("db.table");
        assertThat(descriptor.linkTypes()).containsExactly("reads", "writes");
    }

    @Test
    void declaresTheSixFullDiagnosticCodes() {
        assertThat(descriptor.diagnostics()).containsExactly(
                "ofbiz.entity.reduced_precision",
                "ofbiz.entity.unresolved_entity_name",
                "ofbiz.entity.entity_not_modeled",
                "ofbiz.entity.view_entity_skipped",
                "ofbiz.entity.entity_name_conflict",
                "ofbiz.entity.xml_parse_failure");
    }

    @Test
    void declaresTwoProjectWideIntegrationRules() {
        assertThat(descriptor.integrations()).hasSize(2);
        assertThat(descriptor.integrations()).extracting(PluginIntegrationRule::linkType)
                .containsExactly("reads", "writes");
        assertThat(descriptor.integrations()).allSatisfy(rule -> {
            assertThat(rule.sourceKind()).isEqualTo("java.method");
            assertThat(rule.targetKind()).isEqualTo("db.table");
            assertThat(rule.linkExtractionScope()).isEqualTo(LinkExtractionScope.PROJECT_WIDE);
        });
    }

    @Test
    void declaresTheFilePatternsConfigKey() {
        assertThat(descriptor.configSchema()).hasSize(1);
        PluginConfigKey key = descriptor.configSchema().getFirst();
        assertThat(key.key()).isEqualTo("filePatterns");
        assertThat(key.valueType()).isEqualTo("list<string>");
        assertThat(key.defaultValue()).isEqualTo(java.util.List.of("entitymodel*.xml"));
        assertThat(key.description()).isNotBlank();
    }

    @Test
    void pluginIsDiscoverableViaServiceLoader() {
        boolean found = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .anyMatch(p -> "ofbiz-entity".equals(p.descriptor().id()));
        assertThat(found).isTrue();
    }

    @Test
    void diagnosticSampleLimitIsTen() {
        assertThat(OfbizRetrievalPlugin.DIAGNOSTIC_SAMPLE_LIMIT).isEqualTo(10);
    }
}
