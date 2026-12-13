package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.QueryLiterals;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 472: a second, stricter definition of BM25 support for {@link Bm25SuppressionPolicy}.
 *
 * <p>A query's <b>composite</b> tokens (FR-001) are its whitespace-free runs, trimmed of surrounding
 * quotes, brackets and sentence punctuation, that are shaped like code: a joiner ({@code . _ - : / # $})
 * or a camel / acronym transition. A composite token occurs <b>verbatim</b> in a text (FR-002) when a
 * case-insensitive copy of it stands alone there: no name character touches either end, and no joiner
 * plus name character continues it into a longer joined name. That last rule is what keeps
 * {@code org.openmrs} from counting inside {@code org.openmrs.api.PatientService}, the package-path
 * scatter feature 133 exists to refuse.
 */
final class VerbatimTokenSupport {

    /** FR-008: at most this many composite tokens are considered per query. */
    static final int MAX_COMPOSITE_TOKENS = 16;

    static final int MIN_CODE_POINTS = 3;
    static final int MAX_CODE_POINTS = 200;

    private static final String JOINERS_IN_TOKEN = "._-:/#$";
    /** Unicode White_Space, so a no-break or ideographic space separates tokens too (pre-impl r1). */
    private static final Pattern UNICODE_WHITESPACE = Pattern.compile("(?U)\\s+");

    private VerbatimTokenSupport() {
    }

    /** FR-001: the query's composite tokens, deduplicated case-insensitively, first 16 in query order. */
    static List<String> compositeTokens(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String run : UNICODE_WHITESPACE.split(query)) {
            String token = trim(run);
            if (isComposite(token) && seen.add(token.toLowerCase(Locale.ROOT))) {
                tokens.add(token);
                if (tokens.size() == MAX_COMPOSITE_TOKENS) {
                    break;
                }
            }
        }
        return List.copyOf(tokens);
    }

    /** The case-insensitive literal pattern for one token, compiled once per policy application. */
    static Pattern compile(String token) {
        return Pattern.compile(Pattern.quote(token), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static List<Pattern> compileAll(List<String> tokens) {
        List<Pattern> patterns = new ArrayList<>(tokens.size());
        for (String token : tokens) {
            patterns.add(compile(token));
        }
        return List.copyOf(patterns);
    }

    static boolean anyOccursVerbatim(String text, List<Pattern> tokens) {
        for (Pattern token : tokens) {
            if (occursVerbatim(text, token)) {
                return true;
            }
        }
        return false;
    }

    /** FR-002: some match of {@code token} in {@code text} is bounded and not a piece of a joined name. */
    static boolean occursVerbatim(String text, Pattern token) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        Matcher matcher = token.matcher(text);
        int from = 0;
        while (from < text.length() && matcher.find(from)) {
            if (standsAlone(text, matcher.start(), matcher.end())) {
                return true;
            }
            // Resume one code point after the blocked match's START, so an overlapping copy is tried.
            from = text.offsetByCodePoints(matcher.start(), 1);
        }
        return false;
    }

    /** Feature 480: 472's stand-alone rule now lives in core-api, shared with the index's literal boost. */
    private static boolean standsAlone(String text, int start, int end) {
        return QueryLiterals.standsAlone(text, start, end);
    }

    private static String trim(String run) {
        return QueryLiterals.trim(run);
    }

    private static boolean isComposite(String token) {
        int codePoints = token.codePointCount(0, token.length());
        if (codePoints < MIN_CODE_POINTS || codePoints > MAX_CODE_POINTS) {
            return false;
        }
        int letterOrDigit = 0;
        boolean shaped = false;
        int prev2 = -1;
        int prev = -1;
        for (int i = 0; i < token.length(); ) {
            int cp = token.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) {
                letterOrDigit++;
            }
            if (JOINERS_IN_TOKEN.indexOf(cp) >= 0
                    || (prev >= 0 && Character.isLowerCase(prev) && Character.isUpperCase(cp))
                    || (prev2 >= 0 && Character.isUpperCase(prev2) && Character.isUpperCase(prev)
                            && Character.isLowerCase(cp))) {
                shaped = true;
            }
            prev2 = prev;
            prev = cp;
            i += Character.charCount(cp);
        }
        return shaped && letterOrDigit >= 2;
    }
}
