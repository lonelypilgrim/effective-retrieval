package io.effective.retrieval.plugin.java;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Feature 287 (FR-013/FR-014, data-model §4) — a LOCAL copy of {@code retrieval-plugin-lexical-join}'s
 * {@code LexicalGate.isDistinctiveJoinToken} shape/stopword rules, used at capture time to decide which
 * method-body string literals are curated into the additive {@code java.method} field {@code
 * distinctiveStringLiterals} (see {@link JavaArtifactFields#DISTINCTIVE_STRING_LITERALS}).
 *
 * <p>{@code retrieval-plugin-java-source} MUST NOT depend on {@code retrieval-plugin-lexical-join}
 * (Principle I — no plugin-to-plugin dependency), so the rule is necessarily duplicated here. The
 * cross-module parity test {@code LexicalGateParityTest} (in {@code retrieval-tests}, which may take
 * test-scoped dependencies on BOTH plugins) drives the full accept/reject token matrix through this
 * predicate AND {@code LexicalGate.isDistinctiveJoinToken}, asserting identical verdicts so the two
 * copies cannot silently drift.
 *
 * <p>Package-visible (not {@code public}) and static/stateless — deliberately testable but not part of
 * this plugin's public surface.
 */
final class JavaDistinctiveLiteralPredicate {

    // CONSTANT_CASE: a leading uppercase letter, an optional remainder of the first segment
    // ([A-Z0-9]* — NOT '+', so a single-letter prefix like "C_..." is accepted), then at least one
    // '_'-separated [A-Z0-9]+ segment.
    private static final Pattern CONSTANT_CASE = Pattern.compile("^[A-Z][A-Z0-9]*(_[A-Z0-9]+)+$");
    // Dotted key: a lowercase identifier, then at least one '.'-separated lowercase/digit segment.
    private static final Pattern DOTTED_KEY = Pattern.compile("^[a-z][a-z0-9]*(\\.[a-z0-9]+)+$");
    private static final Pattern PURE_NUMBER = Pattern.compile("^\\d+$");
    private static final Pattern SIZE_DURATION = Pattern.compile("^\\d+[a-zA-Z]{1,2}$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s");

    private static final java.util.Set<String> STOPWORDS = java.util.Set.of(
            "true", "false", "yes", "no", "on", "off", "null", "none", "default", "auto");

    private static final int MIN_LENGTH = 8;

    private JavaDistinctiveLiteralPredicate() {
    }

    /** True iff {@code token} is a distinctive join token per the shared shape/stopword rules. */
    static boolean isDistinctiveJoinToken(String token) {
        if (token == null || token.length() < MIN_LENGTH || isStopword(token)) {
            return false;
        }
        return CONSTANT_CASE.matcher(token).matches() || DOTTED_KEY.matcher(token).matches();
    }

    private static boolean isStopword(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        if (STOPWORDS.contains(lower)) {
            return true;
        }
        if (PURE_NUMBER.matcher(token).matches() || SIZE_DURATION.matcher(token).matches()) {
            return true;
        }
        if (WHITESPACE.matcher(token).find()) {
            return true;
        }
        // A single lowercase dictionary-style word with no separator ('.'/'_') is not distinctive.
        return token.equals(lower) && token.indexOf('.') < 0 && token.indexOf('_') < 0;
    }
}
