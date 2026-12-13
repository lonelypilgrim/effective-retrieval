package io.effective.retrieval.mcp.trace;

import java.util.regex.Pattern;

/**
 * The four booleans computed at capture time from a value and recorded <em>instead</em> of it
 * (FR-002c).
 *
 * <p>A fixed, named list in the capture path — deliberately NOT a configurable expression, so
 * capture can never be widened by configuration. What is configurable is where these apply: the
 * committed (tool, parameter) mapping of FR-016c.
 *
 * <p>At most {@link #MAX_PREFIX} characters of the value are inspected, so an enormous value cannot
 * stall the call path (FR-002d).
 */
public final class DerivedPredicates {

    static final int MAX_PREFIX = 512;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Pattern FQN = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+");
    private static final String GLOB_OR_REGEX_META = "*?[]{}()|+^$\\";

    private DerivedPredicates() {
    }

    public static PredicateSet of(Object value) {
        if (!(value instanceof String raw) || raw.isEmpty()) {
            return new PredicateSet(false, false, false, false);
        }
        String s = raw.length() > MAX_PREFIX ? raw.substring(0, MAX_PREFIX) : raw;
        boolean pathSeparator = s.indexOf('/') >= 0 || s.indexOf('\\') >= 0;
        boolean meta = containsMeta(s);
        boolean fqn = FQN.matcher(s).matches();
        // An FQN is dotted, so it is not a bare identifier; the two are deliberately exclusive so
        // count (d) means "a bare identifier arrived", not "anything identifier-ish arrived".
        boolean identifier = IDENTIFIER.matcher(s).matches();
        return new PredicateSet(identifier, pathSeparator, meta, fqn);
    }

    private static boolean containsMeta(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (GLOB_OR_REGEX_META.indexOf(s.charAt(i)) >= 0) {
                return true;
            }
        }
        return false;
    }
}
