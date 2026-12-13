package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Feature 480: the shape rules for two query-time ranking signals, shared by the verbose-query guard
 * (core runtime) and the BM25 phase (Lucene index) so the two can never disagree about what they mean.
 *
 * <p><b>Lead line.</b> A query whose first line is followed by a blank line reads as a title over a body:
 * the shape of a pasted issue ({@code title + "\n\n" + description}) and of the guard's own reduced
 * query. A stack trace or a log has no blank line under its first line, so its (often generic) first line
 * is not a lead line.
 *
 * <p><b>Literal candidates.</b> A whitespace-delimited token, trimmed of quotes, brackets and trailing
 * punctuation, that joins letters or digits with {@code -}, {@code .}, {@code /} or {@code :}, such as
 * {@code token-validity-seconds}, {@code org.wildfly.security.security-domain} or {@code HTTP/1.1}. These
 * are the strings a report quotes verbatim (configuration keys, capability names, protocol strings) and
 * that an analyzer splits into common words. camelCase-only identifiers are not candidates: identifier
 * tokenization already serves them. A candidate is only a candidate; the BM25 phase decides whether it is
 * rare enough to count.
 */
public final class QueryLiterals {

    // The two signals' strengths live HERE, once (spec gate r4): the guard (core runtime) ships the blank-line
    // shape iff LEAD_BOOST != 1.0 and the literals iff LITERAL_FRACTION > 0, and the BM25 phase (Lucene index)
    // reads the same constants, so the two modules cannot disagree about which signals shipped.
    // Chosen by feature 480's pre-declared grid on the pinned slice (specs/480-issue-query-ranking/measurement/grid.md).
    /** FR-001: the lead line's token clauses are multiplied by this; 1.0 would mean lead weighting is off. */
    public static final double LEAD_BOOST = 2.0;
    /** FR-005: the literal boost as a share of the token search's top score; 0 would mean the boost is off. */
    public static final double LITERAL_FRACTION = 0.5;
    /** FR-005: a literal form matching more documents than this is not rare. */
    public static final int RARE_LITERAL_MAX_DOCS = 5;

    /** At most this many literal candidates per query, in query order. */
    public static final int MAX_LITERALS = 8;

    /** Bounds on one candidate, in code points (472's composite-token bounds). */
    public static final int MIN_CODE_POINTS = 3;
    public static final int MAX_CODE_POINTS = 200;

    /** At most this many dotted-prefix backoff forms per candidate (FR-007). */
    public static final int MAX_BACKOFF = 3;

    private static final Pattern WHITESPACE = Pattern.compile("(?U)\\s+");
    /** A dotted segment that is a Java type name: upper-case start, identifier characters only, some lower case. */
    private static final Pattern JAVA_TYPE_SEGMENT = Pattern.compile("\\p{Lu}[\\p{L}\\p{N}_$]*\\p{Ll}[\\p{L}\\p{N}_$]*");
    private static final Pattern JAVA_IDENTIFIER = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}_$]*");
    private static final String JOINERS = "-./:";
    private static final String TRIM_BOTH = "\"'`()[]{}<>,;!?";
    private static final String TRIM_TRAILING = TRIM_BOTH + ".:/";
    private static final String CONTINUATION_JOINERS = "./-:#";

    private QueryLiterals() {
    }

    /**
     * The lead line: the query's first line when the next line is blank and some later line has
     * searchable content; otherwise {@code null}.
     */
    public static String leadLine(String query) {
        if (query == null || query.isEmpty()) {
            return null;
        }
        String[] lines = query.split("\\R", -1);
        if (lines.length < 3 || !hasSearchableContent(lines[0]) || !lines[1].isBlank()) {
            return null;
        }
        for (int i = 2; i < lines.length; i++) {
            if (hasSearchableContent(lines[i])) {
                return lines[0].strip();
            }
        }
        return null;
    }

    /** The literal candidates of {@code text}, deduplicated case-insensitively, in order, at most {@code max}. */
    public static List<String> candidates(String text, int max) {
        if (text == null || text.isBlank() || max <= 0) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String run : WHITESPACE.split(text)) {
            String token = trim(run);
            if (isLiteral(token) && !forms(token).isEmpty() && seen.add(token.toLowerCase(Locale.ROOT))) {
                out.add(token);
                if (out.size() == max) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * The forms to try for one candidate, most specific first: the candidate itself, then up to
     * {@link #MAX_BACKOFF} shorter dotted prefixes that keep at least two segments. A form whose dotted
     * segments include one starting with an upper-case letter reads as a Java name, not a quoted literal,
     * and is skipped (its prefixes are still tried).
     */
    public static List<String> forms(String candidate) {
        if (isJavaName(candidate)) {
            return List.of();   // `java.lang.IllegalStateException`, `com.acme.UserService.save`: a name, not a quote
        }
        List<String> out = new ArrayList<>();
        String form = candidate;
        for (int backoffs = 0; ; backoffs++) {
            if (isLiteral(form) && !hasUpperCaseSegment(form)) {
                out.add(form);
            }
            int dot = form.lastIndexOf('.');
            // Back off only over a dotted NAME segment: `HTTP/1.1` or `v1.2` must not lose a version digit.
            if (backoffs == MAX_BACKOFF || dot <= 0 || dot + 1 >= form.length()
                    || !Character.isLetter(form.codePointAt(dot + 1))) {
                break;
            }
            String prefix = form.substring(0, dot);
            if (!isLiteral(prefix)) {
                break;   // fewer than two joined parts left
            }
            form = prefix;
        }
        return List.copyOf(out);
    }

    /**
     * Does {@code form} occur in {@code text}, case-insensitively, as a stand-alone run ({@link #standsAlone})?
     * A phrase match over flattened text only nominates a document; this check over its literal content
     * confirms it.
     */
    public static boolean occursVerbatim(String text, String form) {
        if (text == null || form == null || form.isEmpty() || text.length() < form.length()) {
            return false;
        }
        java.util.regex.Matcher matcher = Pattern.compile(Pattern.quote(form),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        int from = 0;
        while (from < text.length() && matcher.find(from)) {
            if (standsAlone(text, matcher.start(), matcher.end())) {
                return true;
            }
            from = text.offsetByCodePoints(matcher.start(), 1);
        }
        return false;
    }

    /**
     * Feature 472's stand-alone rule, shared since 480: the match at {@code [start, end)} is not glued to
     * a name character on either side, and not continued through a joiner ({@code . / - : #}) into one.
     * So {@code customerId} stands alone in {@code o.customerId = ?} only as part of
     * {@code o.customerId}, never as a fragment of {@code o.customerIdx}.
     */
    public static boolean standsAlone(String text, int start, int end) {
        if (start > 0) {
            int before = text.codePointBefore(start);
            if (isNameChar(before)) {
                return false;
            }
            int joinerStart = start - Character.charCount(before);
            if (isContinuationJoiner(before) && joinerStart > 0 && isNameChar(text.codePointBefore(joinerStart))) {
                return false;
            }
        }
        if (end < text.length()) {
            int after = text.codePointAt(end);
            if (isNameChar(after)) {
                return false;
            }
            int next = end + Character.charCount(after);
            if (isContinuationJoiner(after) && next < text.length() && isNameChar(text.codePointAt(next))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNameChar(int cp) {
        return Character.isLetterOrDigit(cp) || cp == '_' || cp == '$';
    }

    private static boolean isContinuationJoiner(int cp) {
        return CONTINUATION_JOINERS.indexOf(cp) >= 0;
    }

    static boolean isLiteral(String token) {
        int length = token.codePointCount(0, token.length());
        if (length < MIN_CODE_POINTS || length > MAX_CODE_POINTS) {
            return false;
        }
        if (token.indexOf('(') >= 0 || token.indexOf(')') >= 0) {
            return false;   // a stack frame or a call (`org.x.Foo.bar(Foo.java:12`), never a quoted literal
        }
        boolean letter = false;
        boolean joined = false;
        for (int i = 0; i < token.length(); ) {
            int cp = token.codePointAt(i);
            int width = Character.charCount(cp);
            if (Character.isLetter(cp)) {
                letter = true;
            }
            if (JOINERS.indexOf(cp) >= 0 && i > 0 && i + width < token.length()
                    && Character.isLetterOrDigit(token.codePointBefore(i))
                    && Character.isLetterOrDigit(token.codePointAt(i + width))) {
                joined = true;
            }
            i += width;
        }
        return letter && joined;
    }

    private static boolean hasUpperCaseSegment(String form) {
        if (form.indexOf('.') < 0) {
            return false;   // `Content-Type`, `X-Forwarded-For`: not dotted, not a Java name
        }
        for (String segment : form.split("\\.")) {
            if (JAVA_TYPE_SEGMENT.matcher(segment).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * A dotted token every segment of which is a plain Java identifier, one of them a type name: a
     * qualified class or member name. Its prefixes are packages, which {@code searchableText} flattens
     * for every member, so backing off would only spend a candidate slot. A token with a non-identifier
     * segment ({@code org.wildfly.security.security-domain.ManagementDomain}) is not one.
     */
    private static boolean isJavaName(String token) {
        if (token.indexOf('.') < 0 || !hasUpperCaseSegment(token)) {
            return false;
        }
        for (String segment : token.split("\\.", -1)) {
            if (!JAVA_IDENTIFIER.matcher(segment).matches()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasSearchableContent(String text) {
        return text != null && text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    /** Feature 472's token trim, shared since 480: quotes and brackets on both ends, {@code . : /} trailing. */
    public static String trim(String run) {
        int start = 0;
        int end = run.length();
        boolean changed = true;
        while (changed && start < end) {
            changed = false;
            if (TRIM_BOTH.indexOf(run.charAt(start)) >= 0) {
                start++;
                changed = true;
            }
            if (start < end && TRIM_TRAILING.indexOf(run.charAt(end - 1)) >= 0) {
                end--;
                changed = true;
            }
        }
        return run.substring(start, end);
    }
}
