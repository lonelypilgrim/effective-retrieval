package io.effective.retrieval.core.api.plugin.sdk;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Central validator for plugin config keys (feature 100, US3).
 *
 * <p>Given a plugin's declared {@link PluginDescriptor#configSchema()} and a
 * {@code pluginSettings.<pluginId>} map, detects keys present in the map but NOT
 * in the known-key set and emits a {@code <pluginId>.unknown_setting} WARN diagnostic
 * per unknown key (FR-011).
 *
 * <p>The <strong>known-key set</strong> is the union of the plugin's declared
 * {@code configSchema} keys and the framework whitelist: {@code roots}, {@code include},
 * {@code exclude}. Framework keys are whitelisted so they are never flagged even when
 * a plugin's schema enumerates only its own plugin-specific keys (O-2).
 *
 * <p>Validation is SKIPPED for plugins with an empty schema (FR-010): a plugin that
 * declares no schema cannot have its keys validated (no false positives).
 *
 * <p>Validation is PER-PLUGIN ISOLATED (FR-012): validating one plugin has no effect
 * on another plugin's settings or indexing.
 *
 * <p>This validator MUST be invoked ONLY on the indexing path (C-4). The introspection
 * surface is purely declarative and MUST NOT invoke this validator.
 *
 * @since 100
 */
public final class PluginConfigValidator {

    private static final String GENERATION_ID = "artifacts-1";
    private static final String SOURCE_LOCATION = "retrieval-profile.yml";

    /** Framework keys owned by PluginRootResolver/FilePatternSelector that must never be flagged as unknown (O-2). */
    private static final Set<String> FRAMEWORK_WHITELIST = Set.of("roots", "include", "exclude", "filePatterns");

    private PluginConfigValidator() {}

    /**
     * Validates {@code pluginSettings} for one plugin against its declared schema.
     *
     * @param pluginId        the plugin's id (for diagnostic namespacing)
     * @param descriptor      the plugin's descriptor (carries the declared {@code configSchema})
     * @param pluginSettings  the {@code pluginSettings.<pluginId>} map (may be {@code null}/empty)
     * @param diagnosticSink  consumer for emitted diagnostics
     */
    public static void validate(
            String pluginId,
            PluginDescriptor descriptor,
            Map<String, Object> pluginSettings,
            Consumer<Diagnostic> diagnosticSink) {
        if (descriptor == null) {
            return;
        }
        List<PluginConfigKey> schema = descriptor.configSchema();
        if (schema == null || schema.isEmpty()) {
            // FR-010: skip validation for plugins with no declared schema
            return;
        }
        if (pluginSettings == null || pluginSettings.isEmpty()) {
            // No settings configured → nothing to validate
            return;
        }

        // Build the known-key set: declared schema keys ∪ framework whitelist (O-2)
        Set<String> knownKeys = schema.stream()
                .map(PluginConfigKey::key)
                .collect(Collectors.toCollection(java.util.HashSet::new));
        knownKeys.addAll(FRAMEWORK_WHITELIST);

        // Detect unknown keys and emit one diagnostic per unknown key (F-9: sorted for determinism)
        pluginSettings.keySet().stream()
                .filter(configKey -> !knownKeys.contains(configKey))
                .sorted()
                .forEach(configKey -> emitUnknownSetting(diagnosticSink, pluginId, configKey, schema));
    }

    private static void emitUnknownSetting(
            Consumer<Diagnostic> sink,
            String pluginId,
            String unknownKey,
            List<PluginConfigKey> schema) {
        if (sink == null) {
            return;
        }
        List<String> validKeys = schema.stream()
                .map(PluginConfigKey::key)
                .sorted()
                .toList();
        // Also include framework keys in the "valid keys" hint so the operator knows
        // the framework keys are not flagged either. Deduplicated: a key may legitimately be
        // both schema-declared and framework-whitelisted (e.g. filePatterns).
        String allValidKeys = java.util.stream.Stream
                .concat(validKeys.stream(), FRAMEWORK_WHITELIST.stream())
                .distinct().sorted()
                .collect(java.util.stream.Collectors.joining(", "));

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("unknownKey", unknownKey);
        details.put("validKeys", allValidKeys);
        details.put("pluginId", pluginId);

        sink.accept(new Diagnostic(
                pluginId + ".unknown_setting",
                DiagnosticSeverity.WARN,
                "pluginSettings." + pluginId + "." + unknownKey + " is not a recognized config key for plugin "
                        + pluginId + "; valid keys: " + allValidKeys,
                List.of(),
                SOURCE_LOCATION,
                List.of(),
                "Remove or correct the key; valid keys for plugin " + pluginId + " are: " + allValidKeys,
                GENERATION_ID,
                pluginId,
                details));
    }
}
