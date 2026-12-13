package io.effective.retrieval.plugin.xmlfallback;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.sdk.PluginSettingsReader;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Feature 294 (FR-001/FR-015) — reads {@code pluginSettings.xml-fallback}: file globs, per-file element cap,
 * and redaction key patterns. Malformed inputs degrade deterministically with bounded diagnostics.
 */
public record XmlFallbackConfig(
        List<String> files,
        int maxElementsPerFile,
        List<Pattern> redactPatterns,
        Set<String> malformedKeys) {

    static final String PLUGIN_ID = "xml-fallback";
    static final String SETTINGS_KEY = "xml-fallback";
    static final String PRODUCER = "xml-fallback";
    static final String MALFORMED_CODE = "xml-fallback.malformed_settings";
    static final String GENERATION_ID = "artifacts-1";
    static final String SETTINGS_SOURCE = "retrieval-profile.yml";
    static final int DEFAULT_MAX_ELEMENTS = 1000;

    private static final PluginSettingsReader<Integer> MAX_ELEMENTS_READER = PluginSettingsReader
            .<Integer>builder(PLUGIN_ID)
            .key("maxElementsPerFile")
            .type(Number.class, n -> ((Number) n).intValue())
            .predicate(v -> v >= 1, ">= 1")
            .defaultValue(DEFAULT_MAX_ELEMENTS)
            .build();

    public static final XmlFallbackConfig INACTIVE = new XmlFallbackConfig(
            List.of(), DEFAULT_MAX_ELEMENTS,
            SecretValueRedactor.resolveKeyPatterns(List.of()).patterns(), Set.of());

    public XmlFallbackConfig {
        files = List.copyOf(files == null ? List.of() : files);
        malformedKeys = malformedKeys == null ? Set.of() : Set.copyOf(malformedKeys);
    }

    public boolean isActive() {
        return !files.isEmpty();
    }

    public static XmlFallbackConfig fromSettings(Map<String, Object> pluginSettings,
            Consumer<Diagnostic> sink) {
        if (pluginSettings == null || !pluginSettings.containsKey(SETTINGS_KEY)) {
            return INACTIVE;
        }
        Object raw = pluginSettings.get(SETTINGS_KEY);
        if (raw == null) {
            return INACTIVE;
        }
        if (!(raw instanceof Map<?, ?> nested)) {
            emitMalformed(sink, "pluginSettings." + SETTINGS_KEY, "expected Map, observed "
                    + simpleType(raw));
            return INACTIVE;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) nested;
        Set<String> malformed = new LinkedHashSet<>();
        List<String> files = parseFiles(block.get("files"), malformed);
        int maxElements = MAX_ELEMENTS_READER.read(block, sink);
        if (block.containsKey("maxElementsPerFile")
                && sink != null
                && block.get("maxElementsPerFile") != null
                && !(block.get("maxElementsPerFile") instanceof Number)) {
            malformed.add("maxElementsPerFile");
        }
        SecretValueRedactor.KeyPatternResolution redaction =
                resolveRedactPatterns(block.get("redactKeyPatterns"), malformed);
        for (String key : malformed) {
            if ("maxElementsPerFile".equals(key)) {
                continue; // PluginSettingsReader already emitted malformed_settings for this key.
            }
            emitMalformed(sink, "pluginSettings." + SETTINGS_KEY + "." + key,
                    "malformed settings key `" + key + "`; degraded deterministically");
        }
        if (files.isEmpty()) {
            return new XmlFallbackConfig(List.of(), maxElements, redaction.patterns(), malformed);
        }
        return new XmlFallbackConfig(files, maxElements, redaction.patterns(), malformed);
    }

    private static List<String> parseFiles(Object raw, Set<String> malformed) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            malformed.add("files");
            return List.of();
        }
        List<String> out = new ArrayList<>();
        boolean sawBad = false;
        for (Object entry : list) {
            if (entry instanceof String s && !s.isBlank()) {
                out.add(s.trim());
            } else {
                sawBad = true;
            }
        }
        if (sawBad) {
            malformed.add("files");
        }
        return List.copyOf(out);
    }

    private static SecretValueRedactor.KeyPatternResolution resolveRedactPatterns(Object raw,
            Set<String> malformed) {
        if (raw == null) {
            return SecretValueRedactor.resolveKeyPatterns(List.of());
        }
        if (!(raw instanceof List<?> list)) {
            malformed.add("redactKeyPatterns");
            return SecretValueRedactor.resolveKeyPatterns(List.of());
        }
        List<String> configured = new ArrayList<>();
        for (Object entry : list) {
            if (entry instanceof String s && !s.isBlank()) {
                configured.add(s.trim());
            }
        }
        SecretValueRedactor.KeyPatternResolution resolution =
                SecretValueRedactor.resolveKeyPatterns(configured);
        if (resolution.malformed()) {
            malformed.add("redactKeyPatterns");
        }
        return resolution;
    }

    static void emitMalformed(Consumer<Diagnostic> sink, String key, String message) {
        if (sink == null) {
            return;
        }
        sink.accept(new Diagnostic(MALFORMED_CODE, DiagnosticSeverity.WARN, message, List.of(),
                SETTINGS_SOURCE, List.of(),
                "Fix pluginSettings." + SETTINGS_KEY + "; the malformed key is ignored or defaulted.",
                GENERATION_ID, PRODUCER, Map.of("key", key)));
    }

    private static String simpleType(Object raw) {
        if (raw instanceof List<?>) {
            return "List";
        }
        if (raw instanceof Map<?, ?>) {
            return "Map";
        }
        return raw.getClass().getSimpleName();
    }
}
