package io.effective.retrieval.plugin.lexicaljoin;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Feature 287 (FR-016/FR-017/FR-018, data-model §4) — the pure-static, stateless anti-fabrication gate.
 * A join fires only when its token passes the appropriate shape gate here AND (separately, in the
 * extractors) the 1:1 uniqueness check (FR-019). No I/O, no state: safe to call from either extractor.
 *
 * <p>The shape/stopword rules here are duplicated in {@code retrieval-plugin-java-source}'s
 * package-visible {@code JavaDistinctiveLiteralPredicate} (java-source cannot depend on this plugin,
 * Principle I); the cross-module {@code LexicalGateParityTest} (in {@code retrieval-tests}) pins the
 * two copies identical over the full accept/reject token matrix.
 */
public final class LexicalGate {

    // CONSTANT_CASE: a leading uppercase letter, an optional remainder of the first segment
    // ([A-Z0-9]* — NOT '+', so a single-letter prefix like "C_..." is accepted — the FR-016 regression
    // pin for the flagship token C_RESOURCES_READBYID), then at least one '_'-separated [A-Z0-9]+
    // segment.
    private static final Pattern CONSTANT_CASE = Pattern.compile("^[A-Z][A-Z0-9]*(_[A-Z0-9]+)+$");
    // Dotted key: a lowercase identifier, then at least one '.'-separated lowercase/digit segment.
    private static final Pattern DOTTED_KEY = Pattern.compile("^[a-z][a-z0-9]*(\\.[a-z0-9]+)+$");
    // FQN: >=2 lowercase package segments, then a single Capitalized simple name. No '$' (inner classes
    // are a v1 Non-Goal, FR-017) and no whitespace.
    private static final Pattern FQN = Pattern.compile("^([a-z][a-z0-9_]*\\.){2,}[A-Z][A-Za-z0-9_]*$");
    private static final Pattern PURE_NUMBER = Pattern.compile("^\\d+$");
    private static final Pattern SIZE_DURATION = Pattern.compile("^\\d+[a-zA-Z]{1,2}$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s");

    private static final Set<String> STOPWORDS = Set.of(
            "true", "false", "yes", "no", "on", "off", "null", "none", "default", "auto");

    private static final int MIN_LENGTH = 8;

    private LexicalGate() {
    }

    /**
     * FR-016 (shape) + FR-018 (stopword): a join-#1 token (a distinctive method-body string literal).
     * CONSTANT_CASE OR dotted-key shape, length >= 8, not a stopword.
     */
    public static boolean isDistinctiveJoinToken(String token) {
        if (token == null || token.length() < MIN_LENGTH || isStopword(token)) {
            return false;
        }
        return CONSTANT_CASE.matcher(token).matches() || DOTTED_KEY.matcher(token).matches();
    }

    /**
     * FR-017 (FQN) + FR-018 (stopword): a join-#2 token (a {@code config.property} value naming a Java
     * class). Rejects inner-class {@code $} FQNs (v1 Non-Goal) and any whitespace-bearing value.
     */
    public static boolean isFqn(String token) {
        if (token == null || isStopword(token)) {
            return false;
        }
        return FQN.matcher(token).matches();
    }

    /**
     * FR-018: rejected regardless of shape when the token is a boolean/{@code null}/{@code default}/
     * {@code auto} literal (case-insensitive), a pure number, a size/duration literal (e.g.
     * {@code 1024m}/{@code 30s}), whitespace-bearing, or a single lowercase dictionary-style word with no
     * separator ({@code .}/{@code _}).
     */
    public static boolean isStopword(String token) {
        if (token == null) {
            return true;
        }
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
