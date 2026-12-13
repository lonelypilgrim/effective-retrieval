package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 100 — PluginConfigValidator: unknown-key detection, framework whitelist, per-plugin isolation.
 *
 * <p>Spec requirements:
 * <ul>
 *   <li>FR-011: emit {@code <id>.unknown_setting} for keys not in (declared schema ∪ framework whitelist).</li>
 *   <li>FR-010: skip validation for plugins with empty schema.</li>
 *   <li>FR-012: per-plugin isolation — one bad plugin does not affect another.</li>
 *   <li>O-2: framework keys {@code roots}/{@code include}/{@code exclude} are whitelisted.</li>
 *   <li>C-4: validator is never invoked from introspection; only indexing path.</li>
 * </ul>
 */
class PluginConfigValidatorTest {

    private static final PluginConfigKey FILE_PATTERNS_KEY =
            new PluginConfigKey("filePatterns", "list<string>", null, "File name globs");

    // --- Unknown key detection ---

    @Test
    void unknownKeyEmitsDedicatedDiagnostic() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of("filePattern", List.of("*.xml")); // typo
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic diag = sink.get(0);
        assertThat(diag.code()).isEqualTo("struts-xml.unknown_setting");
        assertThat(diag.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diag.producer()).isEqualTo("struts-xml");
    }

    @Test
    void unknownKeyDiagnosticListsValidKeys() {
        PluginConfigKey anotherKey = new PluginConfigKey("extensions", "list<string>", null, "Extensions");
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY, anotherKey));
        Map<String, Object> pluginSettings = Map.of("typoKey", "value");
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("freemarker", descriptor, pluginSettings, sink::add);

        assertThat(sink).hasSize(1);
        // The diagnostic details should mention the valid keys
        assertThat(sink.get(0).details()).containsKey("validKeys");
        assertThat(sink.get(0).details()).containsKey("unknownKey");
        assertThat(sink.get(0).details().get("unknownKey")).isEqualTo("typoKey");
    }

    @Test
    void validKeysHintDeduplicatesSchemaAndFrameworkOverlap() {
        // filePatterns is both schema-declared and framework-whitelisted: the hint must list it ONCE,
        // sorted, with no trailing/leading separators (benchmark-caught message bug).
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of("typoKey", "value");
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).hasSize(1);
        String validKeys = (String) sink.get(0).details().get("validKeys");
        assertThat(validKeys).isEqualTo("exclude, filePatterns, include, roots");
    }

    @Test
    void multipleUnknownKeysEachGetDiagnostic() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of(
                "badKey1", "value1",
                "badKey2", "value2");
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        // One diagnostic per unknown key
        assertThat(sink).hasSize(2);
        assertThat(sink).extracting(Diagnostic::code)
                .containsOnly("struts-xml.unknown_setting");
    }

    // --- Declared key passes without diagnostic ---

    @Test
    void declaredKeyDoesNotTriggerDiagnostic() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of("filePatterns", List.of("*.xml"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    @Test
    void allDeclaredKeysPassWithoutDiagnostic() {
        PluginConfigKey ext = new PluginConfigKey("extensions", "list<string>", null, "Extensions");
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY, ext));
        Map<String, Object> pluginSettings = Map.of(
                "filePatterns", List.of("*.ftl"),
                "extensions", List.of(".ftl"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("freemarker", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    // --- Framework whitelist: roots/include/exclude are NOT flagged (O-2) ---

    @Test
    void frameworkKeyRootsIsNotFlagged() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of("roots", List.of("src/main/webapp"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    @Test
    void frameworkKeyIncludeIsNotFlagged() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of("include", List.of("src/**"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    @Test
    void frameworkKeyExcludeIsNotFlagged() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of("exclude", List.of("**/test/**"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    @Test
    void frameworkKeysMixedWithUnknownKeyOnlyFlagsUnknown() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        Map<String, Object> pluginSettings = Map.of(
                "roots", List.of("src/main/webapp"),
                "include", List.of("**/*.xml"),
                "filePatterns", List.of("struts.xml"),
                "typoKey", "oops");
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.unknown_setting");
        assertThat(sink.get(0).details().get("unknownKey")).isEqualTo("typoKey");
    }

    // --- Empty schema → validation skipped (FR-010) ---

    @Test
    void emptySchemaPluginIsSkippedNoFalsePositives() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of());
        Map<String, Object> pluginSettings = Map.of("anyKey", "value");
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("sql-schema", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    @Test
    void nullSchemaPluginIsSkipped() {
        PluginDescriptor descriptor = descriptorWithSchema(null);
        Map<String, Object> pluginSettings = Map.of("anyKey", "value");
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("sql-schema", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    // --- Per-plugin isolation (FR-012) ---

    @Test
    void oneBadPluginDoesNotAffectAnotherPlugin() {
        PluginDescriptor goodDescriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        PluginDescriptor badDescriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));

        Map<String, Object> goodSettings = Map.of("filePatterns", List.of("struts.xml"));
        Map<String, Object> badSettings = Map.of("filePattern", "oops"); // typo

        List<Diagnostic> goodSink = new ArrayList<>();
        List<Diagnostic> badSink = new ArrayList<>();

        // Validate each independently (per-plugin isolation)
        PluginConfigValidator.validate("struts-xml", badDescriptor, badSettings, badSink::add);
        PluginConfigValidator.validate("freemarker", goodDescriptor, goodSettings, goodSink::add);

        assertThat(badSink).hasSize(1).extracting(Diagnostic::code)
                .containsOnly("struts-xml.unknown_setting");
        assertThat(goodSink).isEmpty();
    }

    // --- Null/absent pluginSettings does not crash ---

    @Test
    void nullPluginSettingsProducesNoDiagnostics() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, null, sink::add);

        assertThat(sink).isEmpty();
    }

    @Test
    void emptyPluginSettingsProducesNoDiagnostics() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, Map.of(), sink::add);

        assertThat(sink).isEmpty();
    }

    // --- Mutation-sensitive: correctly-spelled key is NOT flagged ---

    @Test
    void correctlySpelledKeyIsNotFlagged_MutationSensitive() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        // Exactly "filePatterns" (correct) — no diagnostic
        Map<String, Object> pluginSettings = Map.of("filePatterns", List.of("*.xml"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).isEmpty();
    }

    @Test
    void oneCharTypoIsDetected_MutationSensitive() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        // "filePatern" — one 't' missing — must be flagged
        Map<String, Object> pluginSettings = Map.of("filePatern", List.of("*.xml"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink::add);

        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.unknown_setting");
    }

    // --- F-2: filePatterns in framework whitelist — setting filePatterns must NOT emit unknown_setting ---

    @Test
    void filePatternsFrameworkKeyIsNotFlagged() {
        // Plugin schema declares only an unrelated key; setting filePatterns must be silent (whitelist)
        PluginConfigKey unrelatedKey = new PluginConfigKey("someOtherKey", "string", null, "Some key");
        PluginDescriptor descriptor = descriptorWithSchema(List.of(unrelatedKey));
        // pluginSettings has ONLY filePatterns (which is whitelisted, not in schema)
        Map<String, Object> pluginSettings = Map.of("filePatterns", List.of("*.xml"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginConfigValidator.validate("mybatis", descriptor, pluginSettings, sink::add);

        assertThat(sink).as("filePatterns is whitelisted and must NOT emit unknown_setting")
                .isEmpty();
    }

    // --- F-9: deterministic (sorted) order for multiple unknown-key diagnostics ---

    @Test
    void multipleUnknownKeys_emittedInDeterministicSortedOrder() {
        PluginDescriptor descriptor = descriptorWithSchema(List.of(FILE_PATTERNS_KEY));
        // Use a LinkedHashMap with keys inserted in reverse-alpha order to verify sorting
        Map<String, Object> pluginSettings = new LinkedHashMap<>();
        pluginSettings.put("zzzBadKey", "value1");
        pluginSettings.put("aaaBadKey", "value2");
        List<Diagnostic> sink1 = new ArrayList<>();

        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings, sink1::add);

        // First run: verify sorted order — "aaaBadKey" before "zzzBadKey"
        assertThat(sink1).hasSize(2);
        assertThat(sink1.get(0).details().get("unknownKey")).isEqualTo("aaaBadKey");
        assertThat(sink1.get(1).details().get("unknownKey")).isEqualTo("zzzBadKey");

        // Second run with same input: must produce identical order (determinism)
        Map<String, Object> pluginSettings2 = new LinkedHashMap<>();
        pluginSettings2.put("zzzBadKey", "value1");
        pluginSettings2.put("aaaBadKey", "value2");
        List<Diagnostic> sink2 = new ArrayList<>();
        PluginConfigValidator.validate("struts-xml", descriptor, pluginSettings2, sink2::add);

        assertThat(sink2).hasSize(2);
        assertThat(sink2.get(0).details().get("unknownKey")).isEqualTo("aaaBadKey");
        assertThat(sink2.get(1).details().get("unknownKey")).isEqualTo("zzzBadKey");
    }

    // --- Helper ---

    private static PluginDescriptor descriptorWithSchema(List<PluginConfigKey> schema) {
        return new PluginDescriptor(
                "test-plugin", "0.1.0",
                List.of(), List.of(),
                List.of(), List.of(),
                List.of(),
                List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(),
                schema);
    }
}
