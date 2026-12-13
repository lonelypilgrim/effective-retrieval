package io.effective.retrieval.plugin.annotationentrypoint;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 249 (D7, FR-009/FR-014/FR-015) — the framework-agnostic profile config for the
 * annotation-entrypoint plugin, read from {@code pluginSettings.annotation-entrypoint} via the existing
 * generic {@code ProjectProfile.pluginSettings()} mechanism (NO core-api/parser change). Mirrors
 * {@code SqlSchemaConfig.fromSettings}: narrow the per-plugin block to a {@link Map}, read
 * {@code annotations} as a {@code List<String>} and {@code attributeMapping} as a
 * {@code Map<String,String>}, with type-checking + a WARN-on-malformed fallback (recognition degrades to
 * "no annotations configured", never fatal — Principle I useful-when-unconfigured).
 *
 * <p>NO framework annotation name is hardcoded here; the configured names live only in the project profile.
 *
 * @param annotations      configured trigger annotation names (simple names or FQNs), in profile order
 * @param attributeMapping flat {@code annotationAttribute → canonicalField} map (e.g. {@code path →
 *                         urlPatterns}, {@code method → httpMethods})
 */
public record AnnotationEntrypointConfig(List<String> annotations, Map<String, String> attributeMapping) {

    static final String SETTINGS_KEY = "annotation-entrypoint";
    static final String PRODUCER = "annotation-entrypoint";
    static final String MALFORMED_CODE = "annotation-entrypoint.malformed_settings";
    static final String GENERATION_ID = "artifacts-1";
    static final String SETTINGS_SOURCE = "retrieval-profile.yml";

    public static final AnnotationEntrypointConfig EMPTY =
            new AnnotationEntrypointConfig(List.of(), Map.of());

    public AnnotationEntrypointConfig {
        annotations = List.copyOf(annotations == null ? List.of() : annotations);
        attributeMapping = Map.copyOf(attributeMapping == null ? Map.of() : attributeMapping);
    }

    public boolean isEmpty() {
        return annotations.isEmpty();
    }

    public static AnnotationEntrypointConfig fromSettings(Map<String, Object> pluginSettings,
                                                          Consumer<Diagnostic> sink) {
        if (pluginSettings == null || !pluginSettings.containsKey(SETTINGS_KEY)) {
            return EMPTY;
        }
        Object raw = pluginSettings.get(SETTINGS_KEY);
        if (raw == null) {
            return EMPTY;
        }
        if (!(raw instanceof Map<?, ?> nested)) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + " is " + simpleType(raw)
                    + "; expected Map."));
            return EMPTY;
        }
        List<String> annotations = parseAnnotations(nested.get("annotations"),
                nested.containsKey("annotations"), sink);
        Map<String, String> attributeMapping = parseAttributeMapping(nested.get("attributeMapping"),
                nested.containsKey("attributeMapping"), sink);
        return new AnnotationEntrypointConfig(annotations, attributeMapping);
    }

    private static List<String> parseAnnotations(Object raw, boolean keyPresent, Consumer<Diagnostic> sink) {
        if (!keyPresent || raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".annotations is " + simpleType(raw)
                    + "; expected List<String>."));
            return List.of();
        }
        // De-duplicate while preserving profile order (the first occurrence wins for attribute primacy).
        LinkedHashSet<String> coerced = new LinkedHashSet<>();
        for (Object element : list) {
            if (!(element instanceof String s) || s.isBlank()) {
                sink.accept(malformed("pluginSettings." + SETTINGS_KEY
                        + ".annotations contains a non-string/blank element; expected List<String>."));
                return List.of();
            }
            coerced.add(s.trim());
        }
        return List.copyOf(coerced);
    }

    private static Map<String, String> parseAttributeMapping(Object raw, boolean keyPresent,
                                                             Consumer<Diagnostic> sink) {
        if (!keyPresent || raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            sink.accept(malformed("pluginSettings." + SETTINGS_KEY + ".attributeMapping is " + simpleType(raw)
                    + "; expected Map<String,String>."));
            return Map.of();
        }
        Map<String, String> coerced = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isBlank()
                    || !(entry.getValue() instanceof String value) || value.isBlank()) {
                sink.accept(malformed("pluginSettings." + SETTINGS_KEY
                        + ".attributeMapping has a non-string/blank key or value; expected Map<String,String>."));
                return Map.of();
            }
            coerced.put(key.trim(), value.trim());
        }
        return Map.copyOf(coerced);
    }

    private static Diagnostic malformed(String message) {
        return new Diagnostic(MALFORMED_CODE, DiagnosticSeverity.WARN, message, List.of(), SETTINGS_SOURCE,
                List.of(), "Fix the pluginSettings." + SETTINGS_KEY + " block shape; recognition degrades to "
                        + "no annotations configured.", GENERATION_ID, PRODUCER);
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
