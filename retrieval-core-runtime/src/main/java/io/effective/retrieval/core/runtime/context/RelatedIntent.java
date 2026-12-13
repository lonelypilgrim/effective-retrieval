package io.effective.retrieval.core.runtime.context;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Feature 180 (FR-002/FR-010/FR-011) — the v1 intent vocabulary, restricted to {@code understand} and
 * {@code modify}. Deterministic, rule-based interpretation (no LLM): a prompt carrying any of the modify
 * tokens ({@code change|modify|refactor|rename|safe|edit}) resolves to {@link #MODIFY}; otherwise
 * {@link #UNDERSTAND}. Any other value (the analysis's six deferred intents) is rejected as
 * {@code invalid_parameters} BEFORE any work via {@link #parseStrict(String)}.
 */
public enum RelatedIntent {
    UNDERSTAND("understand"),
    MODIFY("modify");

    /** The deterministic modify-signal tokens (FR-010). */
    static final Set<String> MODIFY_TOKENS =
            Set.of("change", "modify", "refactor", "rename", "safe", "edit");

    private final String wire;

    RelatedIntent(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    /**
     * Strict parse of a caller-supplied {@code intent} value (FR-002/FR-012). {@code understand}/{@code
     * modify} (case-insensitive) → that intent; null/blank → null (caller omitted, interpret from prompt);
     * any other value → {@link IllegalArgumentException} (the boundary maps it to {@code invalid_parameters}).
     */
    public static RelatedIntent parseStrict(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (RelatedIntent intent : values()) {
            if (intent.wire.equals(normalized)) {
                return intent;
            }
        }
        throw new IllegalArgumentException("intent must be one of {understand, modify}; got: " + value);
    }

    /** Deterministic rule-based interpretation of a prompt (FR-010). */
    public static RelatedIntent interpret(String prompt) {
        for (String token : tokens(prompt)) {
            if (MODIFY_TOKENS.contains(token)) {
                return MODIFY;
            }
        }
        return UNDERSTAND;
    }

    /** The matched modify tokens (in canonical lowercased order of first appearance) for {@code intentEvidence}. */
    public static java.util.List<String> matchedTokens(String prompt) {
        java.util.List<String> matched = new java.util.ArrayList<>();
        for (String token : tokens(prompt)) {
            if (MODIFY_TOKENS.contains(token) && !matched.contains(token)) {
                matched.add(token);
            }
        }
        return matched;
    }

    private static Set<String> tokens(String prompt) {
        Set<String> tokens = new LinkedHashSet<>();
        if (prompt == null) {
            return tokens;
        }
        for (String raw : prompt.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (!raw.isEmpty()) {
                tokens.add(raw);
            }
        }
        return tokens;
    }
}
