package io.effective.retrieval.core.api.plugin.sdk;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Compiled set of file-name globs for per-plugin file-family filtering (feature 100).
 *
 * <p>Usage:
 * <ul>
 *   <li>{@link #of(String, List, Consumer)} — reads from a plugin's configured {@code filePatterns}
 *       setting; returns {@code null} on any validation failure (caller falls back to its default).</li>
 *   <li>{@link #defaultOf(List)} — builds a selector for use as a plugin's immutable default;
 *       never returns {@code null} (caller-supplied defaults must be safe).</li>
 *   <li>{@link #matches(String)} — matches a BARE FILE NAME (not a relative path, not a full path)
 *       CASE-INSENSITIVELY (D-1: both name and glob are lowercased before matching).</li>
 * </ul>
 *
 * <p><strong>Spec decisions enforced here:</strong>
 * <ul>
 *   <li><strong>D-1</strong>: CASE-INSENSITIVE — both the candidate file name and each configured
 *       glob are lowercased before {@link AntPathMatcher#matches(String)} is called. This preserves
 *       the current {@code Pattern.CASE_INSENSITIVE} behavior of the two regex plugins (struts-xml,
 *       spring-security) whose filename patterns translate to globs and MUST behave identically on
 *       mixed-case names such as {@code Struts.xml} or {@code APPLICATIONCONTEXT-SECURITY-WEB.XML}.</li>
 *   <li><strong>I-1</strong>: FILENAME ONLY — callers must pass {@code path.getFileName().toString()};
 *       the selector operates on that bare name only (no directory separators expected). A relative
 *       path containing {@code /} will not match a {@code *.xml} glob because the {@link AntPathMatcher}
 *       treats {@code *} as matching any character except {@code /}.</li>
 *   <li><strong>FR-005</strong>: WHOLE-OVERRIDE REJECT — if ANY entry in the configured list is
 *       blank, starts with {@code /}, or contains a {@code ..} traversal, the entire override is
 *       rejected (returns {@code null}), one {@code <pluginId>.malformed_settings} diagnostic is
 *       emitted, and the caller falls back to its default. An empty list is also malformed.</li>
 * </ul>
 *
 * @since 100
 */
public final class FilePatternSelector {

    private static final String GENERATION_ID = "artifacts-1";
    private static final String SOURCE_LOCATION = "retrieval-profile.yml";

    private final List<AntPathMatcher> patterns;

    private FilePatternSelector(List<AntPathMatcher> patterns) {
        this.patterns = patterns;
    }

    /**
     * Reads and validates a configured {@code filePatterns} list from a plugin's settings.
     *
     * @param pluginId     the plugin id for diagnostic namespacing
     * @param patterns     the raw list from {@code pluginSettings.<pluginId>.filePatterns}
     * @param diagnosticSink consumer that receives the single malformed_settings diagnostic on failure
     * @return a compiled selector, or {@code null} if the list is invalid (caller falls back to default)
     */
    public static FilePatternSelector of(
            String pluginId,
            List<String> patterns,
            Consumer<Diagnostic> diagnosticSink) {
        if (patterns == null || patterns.isEmpty()) {
            emitMalformed(diagnosticSink, pluginId,
                    "pluginSettings." + pluginId + ".filePatterns must be a non-empty list of glob patterns; "
                            + "falling back to default.",
                    Map.of("key", "pluginSettings." + pluginId + ".filePatterns"));
            return null;
        }
        List<AntPathMatcher> compiled = new ArrayList<>(patterns.size());
        for (String raw : patterns) {
            if (raw == null || raw.isBlank()) {
                emitMalformed(diagnosticSink, pluginId,
                        "pluginSettings." + pluginId + ".filePatterns contains a blank glob pattern; "
                                + "falling back to default.",
                        Map.of("key", "pluginSettings." + pluginId + ".filePatterns"));
                return null;
            }
            String normalized = raw.replace('\\', '/').trim();
            if (normalized.startsWith("/")) {
                emitMalformed(diagnosticSink, pluginId,
                        "pluginSettings." + pluginId + ".filePatterns rejects unsafe glob pattern: " + raw
                                + " (leading '/' not allowed); falling back to default.",
                        Map.of("key", "pluginSettings." + pluginId + ".filePatterns",
                                "rejectedEntry", raw));
                return null;
            }
            if (containsTraversal(normalized)) {
                emitMalformed(diagnosticSink, pluginId,
                        "pluginSettings." + pluginId + ".filePatterns rejects unsafe glob pattern: " + raw
                                + " ('..' traversal not allowed); falling back to default.",
                        Map.of("key", "pluginSettings." + pluginId + ".filePatterns",
                                "rejectedEntry", raw));
                return null;
            }
            // D-1: lowercase the glob so matching is case-insensitive (Locale.ROOT avoids Turkish-I trap)
            compiled.add(new AntPathMatcher(normalized.toLowerCase(Locale.ROOT)));
        }
        return new FilePatternSelector(List.copyOf(compiled));
    }

    /**
     * Builds a selector for use as a plugin's immutable default (no diagnostic emitted; must be safe).
     *
     * @param patterns the default glob list (must be non-null, non-empty, and safe)
     * @return a compiled selector
     */
    public static FilePatternSelector defaultOf(List<String> patterns) {
        if (patterns == null || patterns.isEmpty()) {
            throw new IllegalArgumentException("defaultOf requires a non-empty list of glob patterns");
        }
        List<AntPathMatcher> compiled = new ArrayList<>(patterns.size());
        for (String raw : patterns) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("Default filePatterns must not contain blank entries");
            }
            // D-1: lowercase the glob (Locale.ROOT avoids Turkish-I trap)
            compiled.add(new AntPathMatcher(raw.toLowerCase(Locale.ROOT)));
        }
        return new FilePatternSelector(List.copyOf(compiled));
    }

    /**
     * Returns {@code true} iff the given bare file name matches at least one configured glob.
     *
     * <p>The name is lowercased before matching (D-1, CASE-INSENSITIVE). Pass
     * {@code path.getFileName().toString()} as the argument (I-1, filename only).
     *
     * @param fileName the bare file name (e.g. {@code "struts.xml"}), NOT a path
     * @return {@code true} if any compiled pattern matches
     */
    public boolean matches(String fileName) {
        if (fileName == null) {
            return false;
        }
        // D-1: lowercase the candidate name so both sides are lower-cased before match (Locale.ROOT avoids Turkish-I trap)
        String lower = fileName.toLowerCase(Locale.ROOT);
        for (AntPathMatcher pattern : patterns) {
            if (pattern.matches(lower)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTraversal(String path) {
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static void emitMalformed(
            Consumer<Diagnostic> sink,
            String pluginId,
            String message,
            Map<String, Object> details) {
        if (sink == null) {
            return;
        }
        sink.accept(new Diagnostic(
                pluginId + ".malformed_settings",
                DiagnosticSeverity.WARN,
                message,
                List.of(),
                SOURCE_LOCATION,
                List.of(),
                "Set pluginSettings." + pluginId + ".filePatterns to a non-empty list of safe file-name glob "
                        + "patterns (no leading '/', no '..' traversal); falling back to the plugin's default.",
                GENERATION_ID,
                pluginId,
                new LinkedHashMap<>(details)));
    }
}
