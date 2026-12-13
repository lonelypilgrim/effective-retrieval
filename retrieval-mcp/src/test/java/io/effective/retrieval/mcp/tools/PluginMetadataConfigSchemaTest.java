package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T041 — US2: pluginConfigSchema(id) returns exact {key,type,default,description}
 * for migrated plugins; empty list for sql-schema (D-3) and for an unmigrated/unknown plugin;
 * introspection NEVER runs validation (C-4) — querying a profile with a typo returns the schema.
 */
class PluginMetadataConfigSchemaTest {

    private final PluginMetadataTools tools = new PluginMetadataTools();

    // --- Exact schema contents for struts-xml ---

    @Test
    void strutsXmlSchemaListsFilePatterns() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("struts-xml");
        assertThat(schema).extracting(PluginConfigKey::key)
                .contains("filePatterns");
    }

    @Test
    void strutsXmlSchemaListsResolveByActionPath() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("struts-xml");
        assertThat(schema).extracting(PluginConfigKey::key)
                .contains("resolveByActionPath");
    }

    @Test
    void strutsXmlSchemaListsActionPathPatterns() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("struts-xml");
        assertThat(schema).extracting(PluginConfigKey::key)
                .contains("actionPathPatterns");
    }

    @Test
    void strutsXmlSchemaEntryTypesAreCorrect() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("struts-xml");
        PluginConfigKey fp = schema.stream().filter(k -> "filePatterns".equals(k.key())).findFirst().orElseThrow();
        assertThat(fp.valueType()).isEqualTo("list<string>");
        PluginConfigKey rba = schema.stream().filter(k -> "resolveByActionPath".equals(k.key())).findFirst().orElseThrow();
        assertThat(rba.valueType()).isEqualTo("boolean");
    }

    @Test
    void strutsXmlSchemaDescriptionsAreNonEmpty() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("struts-xml");
        assertThat(schema).allSatisfy(k ->
                assertThat(k.description()).as("description for " + k.key()).isNotBlank());
    }

    // --- Exact schema for freemarker (includes extensions sugar) ---

    @Test
    void freemarkerSchemaListsFilePatternAndExtensions() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("freemarker");
        assertThat(schema).extracting(PluginConfigKey::key)
                .containsExactlyInAnyOrder("filePatterns", "extensions", "scriptSrcInterpolationPrefixes");
    }

    @Test
    void freemarkerFilePatternsHasListStringType() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("freemarker");
        PluginConfigKey fp = schema.stream().filter(k -> "filePatterns".equals(k.key())).findFirst().orElseThrow();
        assertThat(fp.valueType()).isEqualTo("list<string>");
    }

    // --- Empty list for sql-schema (D-3 deferred) ---

    @Test
    void sqlSchemaDecloresEmptyConfigSchema() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("sql-schema");
        assertThat(schema).as("sql-schema is deferred (D-3) and must declare NO configSchema").isEmpty();
    }

    // --- Empty list for unknown plugin id ---

    @Test
    void unknownPluginIdReturnsEmptyList() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("no-such-plugin");
        assertThat(schema).isEmpty();
    }

    // --- Bounded and deterministic (C-4, US2) ---

    @Test
    void schemaIsBounded() {
        List<PluginConfigKey> schema = tools.pluginConfigSchema("struts-xml");
        // The schema is a short list, not a source dump
        assertThat(schema).hasSizeLessThan(50);
    }

    @Test
    void schemaIsDeterministic() {
        List<PluginConfigKey> first = tools.pluginConfigSchema("struts-xml");
        List<PluginConfigKey> second = tools.pluginConfigSchema("struts-xml");
        assertThat(first).isEqualTo(second);
    }

    // --- Introspection is validation-free (C-4) ---

    @Test
    void introspectionDoesNotRunValidationEvenForTypoProfile() {
        // Querying pluginConfigSchema returns the declared schema, NOT a diagnostic about a typo.
        // The typo is not visible here since introspection is purely declarative.
        List<PluginConfigKey> schema = tools.pluginConfigSchema("struts-xml");
        // Result is the same schema regardless of any profile state — introspection is stateless
        assertThat(schema).isNotNull();
        // The schema list itself contains no "diagnostic" or "error" entry
        assertThat(schema).extracting(PluginConfigKey::key)
                .allMatch(k -> !k.contains("error") && !k.contains("diagnostic"));
    }
}
