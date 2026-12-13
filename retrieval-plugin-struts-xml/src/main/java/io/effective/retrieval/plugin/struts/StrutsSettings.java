package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 070 — resolved struts-xml plugin settings governing the OPT-IN
 * action-path → Spring-bean resolution tier.
 *
 * <p>Read from the narrowed sub-map {@code pluginSettings.struts-xml}. Mirrors the
 * hand-rolled per-key parsing of {@code SearchSettings} (feature 066) so each
 * malformed key emits exactly one {@code struts-xml.malformed_settings} WARN and
 * falls back to that key's default. Absent keys keep the default and emit no WARN.
 *
 * <ul>
 *   <li>{@code resolveByActionPath} (boolean, default {@code true} since feature 079) — master gate.
 *   <li>{@code actionPathPatterns} (list of Ant globs, default {@code ["/**"]}) —
 *       scopes which action paths participate. A valid list of non-blank strings
 *       REPLACES the default; an empty list or a non-string/blank element is
 *       treated as malformed (default + WARN) — disabling all paths is already
 *       expressed by {@code resolveByActionPath: false}.
 * </ul>
 */
final class StrutsSettings {

    static final String DIAGNOSTIC_CODE = "struts-xml.malformed_settings";
    static final String PRODUCER = "struts-xml";
    static final String GENERATION_ID = "artifacts-1";
    static final String SOURCE_LOCATION = "retrieval-profile.yml";
    static final String STRUTS_SETTINGS_KEY = "struts-xml";
    static final String RESOLVE_BY_ACTION_PATH_KEY = "resolveByActionPath";
    static final String ACTION_PATH_PATTERNS_KEY = "actionPathPatterns";

    static final List<String> DEFAULT_ACTION_PATH_PATTERNS = List.of("/**");

    // Feature 079: default ON. The path tier is a structural no-op on apps that do NOT use the
    // Struts1+Spring DelegatingActionProxy convention (no bean is named like an action path there), so
    // enabling it by default is byte-identical on non-convention apps and only adds correct links on
    // convention apps. A project can still opt out with resolveByActionPath: false.
    static final StrutsSettings DEFAULT = new StrutsSettings(true, DEFAULT_ACTION_PATH_PATTERNS);

    private final boolean resolveByActionPath;
    private final List<String> actionPathPatterns;
    private final List<AntPathMatcher> compiledPatterns;

    private StrutsSettings(boolean resolveByActionPath, List<String> actionPathPatterns) {
        this.resolveByActionPath = resolveByActionPath;
        this.actionPathPatterns = List.copyOf(actionPathPatterns);
        List<AntPathMatcher> compiled = new ArrayList<>(actionPathPatterns.size());
        for (String pattern : actionPathPatterns) {
            compiled.add(new AntPathMatcher(pattern));
        }
        this.compiledPatterns = List.copyOf(compiled);
    }

    boolean enabled() {
        return resolveByActionPath;
    }

    List<String> actionPathPatterns() {
        return actionPathPatterns;
    }

    /** True when {@code path} is non-blank and matches at least one configured pattern. */
    boolean pathMatches(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        for (AntPathMatcher matcher : compiledPatterns) {
            if (matcher.matches(path)) {
                return true;
            }
        }
        return false;
    }

    static StrutsSettings from(ProjectProfile profile, Consumer<Diagnostic> diagnosticSink) {
        if (profile == null) {
            return DEFAULT;
        }
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null || pluginSettings.isEmpty()) {
            return DEFAULT;
        }
        Object strutsRaw = pluginSettings.get(STRUTS_SETTINGS_KEY);
        if (strutsRaw == null) {
            return DEFAULT;
        }
        if (!(strutsRaw instanceof Map<?, ?> strutsMap)) {
            emit(diagnosticSink,
                    "pluginSettings.struts-xml must be a Map; observed type: " + simpleType(strutsRaw),
                    Map.of("key", "pluginSettings.struts-xml",
                            "observedType", strutsRaw.getClass().getSimpleName()),
                    "Set pluginSettings.struts-xml to a Map of struts-xml settings; falling back to defaults.");
            return DEFAULT;
        }
        boolean enabled = parseEnabled(strutsMap, diagnosticSink);
        List<String> patterns = parsePatterns(strutsMap, diagnosticSink);
        return new StrutsSettings(enabled, patterns);
    }

    private static boolean parseEnabled(Map<?, ?> strutsMap, Consumer<Diagnostic> diagnosticSink) {
        Object raw = strutsMap.get(RESOLVE_BY_ACTION_PATH_KEY);
        if (raw == null) {
            return true; // Feature 079: default ON (absent ⇒ default).
        }
        if (!(raw instanceof Boolean flag)) {
            emit(diagnosticSink,
                    "pluginSettings.struts-xml.resolveByActionPath must be a Boolean; observed type: "
                            + simpleType(raw),
                    Map.of("key", "pluginSettings.struts-xml.resolveByActionPath",
                            "observedType", raw.getClass().getSimpleName()),
                    "Set pluginSettings.struts-xml.resolveByActionPath to true or false; falling back to true (default).");
            return true; // malformed ⇒ default ON
        }
        return flag;
    }

    private static List<String> parsePatterns(Map<?, ?> strutsMap, Consumer<Diagnostic> diagnosticSink) {
        Object raw = strutsMap.get(ACTION_PATH_PATTERNS_KEY);
        if (raw == null) {
            return DEFAULT_ACTION_PATH_PATTERNS;
        }
        if (!(raw instanceof List<?> list)) {
            emit(diagnosticSink,
                    "pluginSettings.struts-xml.actionPathPatterns must be a non-empty List of strings; "
                            + "observed type: " + simpleType(raw),
                    Map.of("key", "pluginSettings.struts-xml.actionPathPatterns",
                            "observedType", raw.getClass().getSimpleName()),
                    patternsRecoveryHint());
            return DEFAULT_ACTION_PATH_PATTERNS;
        }
        if (list.isEmpty()) {
            emit(diagnosticSink,
                    "pluginSettings.struts-xml.actionPathPatterns must be a non-empty List of strings; "
                            + "observed an empty list (disable via resolveByActionPath: false instead).",
                    Map.of("key", "pluginSettings.struts-xml.actionPathPatterns", "observedValue", "[]"),
                    patternsRecoveryHint());
            return DEFAULT_ACTION_PATH_PATTERNS;
        }
        List<String> parsed = new ArrayList<>();
        for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
                parsed.add(text);
            } else {
                emit(diagnosticSink,
                        "pluginSettings.struts-xml.actionPathPatterns must contain only non-blank strings; "
                                + "observed element type: "
                                + (element == null ? "null" : element.getClass().getSimpleName()),
                        Map.of("key", "pluginSettings.struts-xml.actionPathPatterns",
                                "observedElementType",
                                element == null ? "null" : element.getClass().getSimpleName()),
                        patternsRecoveryHint());
                return DEFAULT_ACTION_PATH_PATTERNS;
            }
        }
        return List.copyOf(parsed);
    }

    private static String patternsRecoveryHint() {
        return "Set pluginSettings.struts-xml.actionPathPatterns to a non-empty list of Ant glob strings; "
                + "falling back to the default [\"/**\"].";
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
