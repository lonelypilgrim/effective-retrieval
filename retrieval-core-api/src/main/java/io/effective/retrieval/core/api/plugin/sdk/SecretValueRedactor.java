package io.effective.retrieval.core.api.plugin.sdk;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Feature 294 (FR-009) — shared key-name redaction helper extracted from the properties plugin.
 * Redacts by KEY pattern match (never value content inspection), else truncates to the value cap.
 */
public final class SecretValueRedactor {

    public static final String REDACTED = "[REDACTED]";
    public static final int DEFAULT_MAX_VALUE_LENGTH = 2_000;

    public static final List<String> DEFAULT_REDACT_KEY_PATTERNS = List.of(
            "password", "passwd", "secret", "token", "api[._-]?key", "credential");

    private static final List<Pattern> COMPILED_DEFAULTS = compileAll(DEFAULT_REDACT_KEY_PATTERNS);

    private SecretValueRedactor() {
    }

    /**
     * Resolves redaction patterns from operator config. A non-empty list with at least one compilable
     * pattern REPLACES the defaults. Empty input or no compilable patterns revert to defaults.
     *
     * @return resolution with {@code malformed=true} when the operator supplied patterns but none compiled
     */
    public static KeyPatternResolution resolveKeyPatterns(List<String> configured) {
        if (configured == null || configured.isEmpty()) {
            return new KeyPatternResolution(COMPILED_DEFAULTS, false);
        }
        List<Pattern> compiled = new ArrayList<>();
        boolean skipped = false;
        for (String regex : configured) {
            if (regex == null || regex.isBlank()) {
                skipped = true;
                continue;
            }
            try {
                compiled.add(Pattern.compile(regex.trim(), Pattern.CASE_INSENSITIVE));
            } catch (java.util.regex.PatternSyntaxException ex) {
                skipped = true;
            }
        }
        if (compiled.isEmpty()) {
            return new KeyPatternResolution(COMPILED_DEFAULTS, skipped || !configured.isEmpty());
        }
        return new KeyPatternResolution(List.copyOf(compiled), skipped);
    }

    /** Redact-by-key (deterministic), else length-cap. Never inspects value content for secrets. */
    public static String scrub(String key, String value, List<Pattern> patterns) {
        return scrub(key, value, patterns, DEFAULT_MAX_VALUE_LENGTH);
    }

    /**
     * Feature 470: {@link #scrub(String, String, List)} with a caller-chosen length cap. The Java field
     * {@code value} uses a larger cap than the properties and xml-fallback plugins, which keep
     * {@link #DEFAULT_MAX_VALUE_LENGTH} through the three-argument form.
     */
    public static String scrub(String key, String value, List<Pattern> patterns, int maxLength) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (isRedactedKey(key, patterns)) {
            return REDACTED;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    /**
     * Feature 470: true iff {@code key} names a credential under the effective patterns. A null or
     * empty pattern list means the defaults; a null key never matches, and an empty key is tested like
     * any other (a pattern such as {@code .*} matches it, as it did before 470). This is the predicate
     * {@link #scrub} redacts on, exposed so a plugin can withhold a value bound to such a key without
     * a key of its own (a Java body literal assigned to {@code password}, say).
     */
    public static boolean isRedactedKey(String key, List<Pattern> patterns) {
        if (key == null) {
            return false;
        }
        List<Pattern> effective = patterns == null || patterns.isEmpty() ? COMPILED_DEFAULTS : patterns;
        for (Pattern pattern : effective) {
            if (pattern.matcher(key).find()) {
                return true;
            }
        }
        return false;
    }

    public record KeyPatternResolution(List<Pattern> patterns, boolean malformed) {
    }

    private static List<Pattern> compileAll(List<String> regexes) {
        List<Pattern> out = new ArrayList<>(regexes.size());
        for (String regex : regexes) {
            out.add(Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
        }
        return List.copyOf(out);
    }
}
