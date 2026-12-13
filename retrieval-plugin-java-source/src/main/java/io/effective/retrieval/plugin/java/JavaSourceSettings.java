package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 089 — resolved java-source plugin settings governing the OPT-IN, DEFAULT-OFF
 * symbol-solver resolution lane.
 *
 * <p>Read from the narrowed sub-map {@code pluginSettings.java-source}. Mirrors the hand-rolled
 * per-key parsing of {@link StrutsSettings} (feature 070): each malformed key emits exactly one
 * {@code java-source.malformed_settings} WARN and falls back to that key's default. Absent keys keep
 * the default and emit no WARN (so the OFF default path is byte-identical to pre-089 behavior — no
 * diagnostic, no behavior change).
 *
 * <ul>
 *   <li>{@code symbolSolver} (boolean, default {@code false}) — master gate for the symbol-solver lane.
 *   <li>{@code resolveDependencyJars} (boolean, default {@code false}) — optional {@code JarTypeSolver}
 *       over discovered dependency jars (external-supertype enrichment).
 *   <li>{@code referencesType} (switch: {@code on}/{@code off}/{@code true}/{@code false}, default
 *       {@link #REFERENCES_TYPE_DEFAULT}) — feature 490's {@code references_type} link.
 * </ul>
 */
final class JavaSourceSettings {

    static final String DIAGNOSTIC_CODE = "java-source.malformed_settings";
    static final String PRODUCER = "java-source";
    static final String GENERATION_ID = "artifacts-1";
    static final String SOURCE_LOCATION = "retrieval-profile.yml";
    static final String JAVA_SOURCE_SETTINGS_KEY = "java-source";
    static final String SYMBOL_SOLVER_KEY = "symbolSolver";
    static final String RESOLVE_DEPENDENCY_JARS_KEY = "resolveDependencyJars";
    static final String REFERENCES_TYPE_KEY = "referencesType";

    /**
     * Feature 490 (FR-019) shipped it off; feature 492's registered gate (registration e7bbd4ee, verdict GO, c1-c7 on
     * OpenMRS and Shopizer) flipped it on. {@code off} in the profile restores the pre-490 index exactly.
     */
    static final boolean REFERENCES_TYPE_DEFAULT = true;

    static final JavaSourceSettings DEFAULT = new JavaSourceSettings(false, false, REFERENCES_TYPE_DEFAULT);

    private final boolean symbolSolver;
    private final boolean resolveDependencyJars;
    private final boolean referencesType;

    private JavaSourceSettings(boolean symbolSolver, boolean resolveDependencyJars, boolean referencesType) {
        this.symbolSolver = symbolSolver;
        this.resolveDependencyJars = resolveDependencyJars;
        this.referencesType = referencesType;
    }

    /** Feature 490: whether the {@code references_type} link extractor emits anything. */
    boolean referencesType() {
        return referencesType;
    }

    boolean symbolSolverEnabled() {
        return symbolSolver;
    }

    boolean resolveDependencyJars() {
        return resolveDependencyJars;
    }

    static JavaSourceSettings from(ProjectProfile profile, Consumer<Diagnostic> diagnosticSink) {
        if (profile == null) {
            return DEFAULT;
        }
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null || pluginSettings.isEmpty()) {
            return DEFAULT;
        }
        Object raw = pluginSettings.get(JAVA_SOURCE_SETTINGS_KEY);
        if (raw == null) {
            return DEFAULT;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            emit(diagnosticSink,
                    "pluginSettings.java-source must be a Map; observed type: " + simpleType(raw),
                    Map.of("key", "pluginSettings.java-source",
                            "observedType", raw.getClass().getSimpleName()),
                    "Set pluginSettings.java-source to a Map of java-source settings; falling back to defaults.");
            return DEFAULT;
        }
        boolean symbolSolver = parseBoolean(map, SYMBOL_SOLVER_KEY, diagnosticSink);
        boolean jars = parseBoolean(map, RESOLVE_DEPENDENCY_JARS_KEY, diagnosticSink);
        boolean referencesType = parseSwitch(map, REFERENCES_TYPE_KEY, REFERENCES_TYPE_DEFAULT, diagnosticSink);
        return new JavaSourceSettings(symbolSolver, jars, referencesType);
    }

    /**
     * Feature 490 (research R7): an on/off switch. YAML 1.1 may deliver {@code on} as a Boolean or as a string,
     * so both are accepted: a Boolean, or {@code on}/{@code off}/{@code true}/{@code false} in any case, trimmed.
     * Anything else is one {@code java-source.malformed_settings} WARN and the value is OFF.
     */
    private static boolean parseSwitch(Map<?, ?> map, String key, boolean absentDefault,
            Consumer<Diagnostic> diagnosticSink) {
        Object raw = map.get(key);
        if (raw == null) {
            return absentDefault;
        }
        if (raw instanceof Boolean flag) {
            return flag;
        }
        if (raw instanceof String text) {
            String value = text.trim().toLowerCase(java.util.Locale.ROOT);
            if (value.equals("on") || value.equals("true")) {
                return true;
            }
            if (value.equals("off") || value.equals("false")) {
                return false;
            }
        }
        emit(diagnosticSink,
                "pluginSettings.java-source." + key + " must be on, off, true or false; observed: "
                        + (raw instanceof String ? "\"" + raw + "\"" : simpleType(raw)),
                Map.of("key", "pluginSettings.java-source." + key,
                        "observedType", raw.getClass().getSimpleName()),
                "Set pluginSettings.java-source." + key + " to on or off; falling back to off.");
        return false;
    }

    private static boolean parseBoolean(Map<?, ?> map, String key, Consumer<Diagnostic> diagnosticSink) {
        Object raw = map.get(key);
        if (raw == null) {
            return false; // absent ⇒ default OFF
        }
        if (!(raw instanceof Boolean flag)) {
            emit(diagnosticSink,
                    "pluginSettings.java-source." + key + " must be a Boolean; observed type: " + simpleType(raw),
                    Map.of("key", "pluginSettings.java-source." + key,
                            "observedType", raw.getClass().getSimpleName()),
                    "Set pluginSettings.java-source." + key + " to true or false; falling back to false (default).");
            return false; // malformed ⇒ default OFF
        }
        return flag;
    }

    private static void emit(Consumer<Diagnostic> diagnosticSink, String message,
            Map<String, Object> details, String recoveryHint) {
        if (diagnosticSink == null) {
            return;
        }
        diagnosticSink.accept(new Diagnostic(
                DIAGNOSTIC_CODE,
                DiagnosticSeverity.WARN,
                message,
                List.of(),
                SOURCE_LOCATION,
                List.of(),
                recoveryHint,
                GENERATION_ID,
                PRODUCER,
                details));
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
